package com.cinema.management.service.announcement;

import com.cinema.management.model.dto.request.AnnouncementRequest;
import com.cinema.management.model.entity.announcement.Announcement;
import com.cinema.management.model.entity.announcement.Announcement.Audience;
import com.cinema.management.model.entity.announcement.Announcement.Kind;
import com.cinema.management.model.entity.announcement.Announcement.Status;
import com.cinema.management.repository.account.UserRepository;
import com.cinema.management.repository.announcement.*;
import com.cinema.management.repository.announcement.AnnouncementRecipientRepository.Account;
import com.cinema.management.repository.announcement.AnnouncementRepository.Draft;
import com.cinema.management.service.cache.movie.MovieCatalogCache;
import com.cinema.management.service.email.AnnouncementEmail;
import com.cinema.management.service.email.EmailSender;
import com.cinema.management.util.Vietnam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

/** What the admin can do with announcements. AnnouncementMailer publishes and sends them. */
@Service
public class AnnouncementService {
    static final int MAXIMUM_TITLE = 100, MAXIMUM_BODY = 4000, MAXIMUM_URL = 500;
    /** How many events the admin can send by email within 24 hours, for example to different groups of customers. */
    static final int ADVERTISING_PER_DAY = 20;
    /** Decree 91/2020/ND-CP, article 13: at most three advertising emails to one address within 24 hours. */
    static final int ADVERTISING_PER_PERSON = 3;
    private static final Limit HISTORY = Limit.of(30);
    /** SQL Server accepts 2,100 parameters in one statement. */
    private static final int AT_ONCE = 1000;

    /** The form was not accepted; the message is for the admin. */
    public static class InvalidAnnouncement extends RuntimeException {
        InvalidAnnouncement(String message) { super(message); }
    }

    public record HistoryItem(int id, String title, boolean event, String time, boolean onWeb, boolean byEmail,
                              long total, long sent, long failed, long skipped, Status status) { }
    public record Review(int id, String title, boolean event, boolean onWeb, boolean byEmail, long recipients,
                         long unconfirmed, long saturated, String sendAt) { }
    public record MovieOption(int id, String title) { }
    /** What the page shows: the form of an announcement or, before it is sent, its review. Both can be missing. */
    public record View(AnnouncementRequest form, Review review, List<HistoryItem> history) { }

    private final AnnouncementRepository announcements;
    private final AnnouncementRecipientRepository recipients;
    private final UserRepository users;
    private final MovieCatalogCache movies;
    private final AnnouncementBoard board;
    private final AnnouncementTables tables;
    private final MarketingConsentService consents;
    private final EmailSender emails;
    private final TransactionTemplate transaction;
    private final String baseUrl;
    private final String phone;

    public AnnouncementService(AnnouncementRepository announcements, AnnouncementRecipientRepository recipients,
                               UserRepository users, MovieCatalogCache movies, AnnouncementBoard board,
                               AnnouncementTables tables, MarketingConsentService consents, EmailSender emails,
                               PlatformTransactionManager transactions,
                               @Value("${cinema.public-base-url:http://localhost:8080}") String baseUrl,
                               @Value("${cinema.contact.phone:}") String phone) {
        this.announcements = announcements;
        this.recipients = recipients;
        this.users = users;
        this.movies = movies;
        this.board = board;
        this.tables = tables;
        this.consents = consents;
        this.emails = emails;
        this.transaction = new TransactionTemplate(transactions);
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.phone = phone;
    }

    public boolean isAvailable() { return tables.isPresent(); }

    public List<MovieOption> movies() {
        return movies.getCards().stream().map(movie -> new MovieOption(movie.movieId(), movie.title()))
                .sorted(Comparator.comparing(MovieOption::title, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    /** All customers, also those who cannot receive anything, so that nobody seems to be missing. */
    @Transactional(readOnly = true)
    public List<Account> customers() { return isAvailable() ? recipients.findCustomers() : List.of(); }

    /** Everything for one page in one transaction. */
    @Transactional(readOnly = true)
    public View view(Integer id, boolean reviewing) {
        Review review = id != null && reviewing ? review(id).orElse(null) : null;
        return new View(id != null && review == null ? load(id).orElse(null) : null, review, history());
    }

    @Transactional(readOnly = true)
    public List<HistoryItem> history() {
        return announcements.findProgress(HISTORY).stream().map(item -> new HistoryItem(item.id(), item.title(),
                item.kind() == Kind.EVENT, Vietnam.moment(item.publishedAtUtc() != null ? item.publishedAtUtc()
                        : item.sendAtUtc() != null ? item.sendAtUtc() : item.createdAtUtc()),
                item.onWeb(), item.byEmail(), item.total(), item.sent(), item.failed(), item.skipped(), item.status())).toList();
    }

    /** The form for a draft or, for an announcement that was sent before, for a new one with the same text. */
    @Transactional(readOnly = true)
    public Optional<AnnouncementRequest> load(int id) {
        return announcements.findById(id).map(value -> {
            boolean draft = value.getStatus() == Status.DRAFT;
            var form = new AnnouncementRequest();
            form.setId(draft ? id : null);
            form.setKind(value.getKind()); form.setTitle(value.getTitle()); form.setBody(value.getBody());
            form.setImageUrl(value.getImageUrl() == null ? "" : value.getImageUrl());
            form.setLink(value.getLinkPath() == null ? "" : value.getLinkPath().startsWith("/movies/")
                    ? value.getLinkPath().substring(value.getLinkPath().lastIndexOf('/') + 1) : "schedule");
            form.setOnWeb(value.isOnWeb()); form.setByEmail(value.isByEmail());
            if (value.isByEmail() && value.getAudience() == Audience.ALL) form.setAudience(Audience.ALL);
            else if (value.isByEmail()) form.setRecipientIds((value.getAudience() == Audience.SELECTED
                    ? recipients.findUserIds(id) : recipients.findEligibleIds(id)).stream().map(String::valueOf).collect(Collectors.joining(",")));
            if (draft) {
                form.setWebUntil(value.getWebUntil());
                if (value.getSendAtUtc() != null) form.setSendAt(LocalDateTime.ofInstant(value.getSendAtUtc(), Vietnam.ZONE));
            }
            return form;
        });
    }

    public int save(AnnouncementRequest form, int adminId) {
        String link = linkPath(form.getLink()); // Inside the writing transaction the films would not come from the cache.
        return Objects.requireNonNull(transaction.execute(status -> save(form, link, adminId)));
    }

    private int save(AnnouncementRequest form, String link, int adminId) {
        Announcement value = form.getId() == null ? new Announcement() : announcements.findById(form.getId())
                .filter(found -> found.getStatus() == Status.DRAFT)
                .orElseThrow(() -> new InvalidAnnouncement("Thông báo này đã được gửi nên không sửa được nữa."));
        boolean hadRecipients = value.getAudience() == Audience.SELECTED;
        fill(value, form, link);
        List<Integer> chosen = value.isByEmail() && value.getAudience() == Audience.SELECTED ? chosen(form) : List.of();
        Instant now = Instant.now();
        if (value.getCreatedAtUtc() == null) {
            value.setCreatedAtUtc(now);
            value.setCreatedBy(users.getReferenceById(adminId));
        }
        int id = announcements.save(value).getAnnouncementId();
        if (hadRecipients) recipients.clear(id);
        for (int from = 0; from < chosen.size(); from += AT_ONCE) {
            recipients.select(id, chosen.subList(from, Math.min(chosen.size(), from + AT_ONCE)), now);
        }
        return id;
    }

    /** A draft may still be without recipients, an announcement that is about to be sent may not. */
    public void requireRecipients(AnnouncementRequest form) {
        if (form.isByEmail() && form.getAudience() != Audience.ALL && chosen(form).isEmpty()) throw nobody();
    }

    private static InvalidAnnouncement nobody() {
        return new InvalidAnnouncement("Chưa có người nhận email. Hãy chọn trong danh sách, chọn Gửi tất cả hoặc bỏ chọn gửi email.");
    }

    private static List<Integer> chosen(AnnouncementRequest form) {
        if (form.getRecipientIds() == null || form.getRecipientIds().isBlank()) return List.of();
        try {
            return Arrays.stream(form.getRecipientIds().split(",")).map(String::strip).map(Integer::valueOf).distinct().toList();
        } catch (NumberFormatException exception) {
            throw new InvalidAnnouncement("Danh sách người nhận không đúng. Hãy tải lại trang và chọn lại.");
        }
    }

    /** The email as this admin would receive it, without saving anything. */
    public AnnouncementEmail preview(AnnouncementRequest form, String fullName) {
        var value = new Announcement();
        fill(value, form, linkPath(form.getLink()));
        return email(value, fullName, baseUrl + "/email/unsubscribe");
    }

    public void sendTest(AnnouncementRequest form, String fullName, String recipient) {
        AnnouncementEmail email = preview(form, fullName);
        emails.sendHtmlEmail(recipient, "[Gửi thử] " + email.subject(), email.html()).join();
    }

    @Transactional(readOnly = true)
    public Optional<Review> review(int id) {
        Instant now = Instant.now();
        return announcements.findDraft(id).map(draft -> {
            Announcement value = draft.announcement();
            boolean event = value.getKind() == Kind.EVENT, byEmail = value.isByEmail();
            return new Review(id, value.getTitle(), event, value.isOnWeb(), byEmail,
                    byEmail ? draft.recipients() : 0, byEmail ? draft.unconfirmed() : 0,
                    byEmail && event ? recipients.countSaturated(id, time(value, now).minus(Duration.ofDays(1)), ADVERTISING_PER_PERSON) : 0,
                    value.getSendAtUtc() == null || !value.getSendAtUtc().isAfter(now) ? null : Vietnam.moment(value.getSendAtUtc()));
        });
    }

    /** Hands a draft over to the mailer. Pressing the button twice sends it once. */
    @Transactional
    public void send(int id) {
        Draft draft = announcements.findDraft(id)
                .orElseThrow(() -> new InvalidAnnouncement("Thông báo này đã được gửi hoặc không còn tồn tại."));
        Announcement value = draft.announcement();
        if (value.isByEmail() && draft.recipients() == 0) throw nobody();
        Instant now = Instant.now();
        Instant time = time(value, now);
        if (value.isByEmail() && value.getKind() == Kind.EVENT && announcements.countAdvertising(id,
                time.minus(Duration.ofDays(1)), time.plus(Duration.ofDays(1))) >= ADVERTISING_PER_DAY) {
            throw new InvalidAnnouncement("Đã có " + ADVERTISING_PER_DAY
                    + " email sự kiện trong 24 giờ quanh thời điểm này. Hãy chọn ngày khác.");
        }
        if (announcements.schedule(id, time) == 0) throw new InvalidAnnouncement("Thông báo này đã được gửi.");
    }

    private static Instant time(Announcement value, Instant now) {
        return value.getSendAtUtc() == null || value.getSendAtUtc().isBefore(now) ? now : value.getSendAtUtc();
    }

    @Transactional
    public boolean stop(int id) {
        return announcements.changeStatus(id, List.of(Status.SCHEDULED, Status.SENDING), Status.STOPPED) == 1;
    }

    @Transactional
    public void hide(int id) {
        announcements.hide(id);
        board.refresh();
    }

    AnnouncementEmail email(Announcement value, String fullName, int userId) {
        return email(value, fullName, value.getKind() == Kind.EVENT
                ? baseUrl + "/email/unsubscribe?token=" + consents.token(userId) : "");
    }

    private AnnouncementEmail email(Announcement value, String fullName, String unsubscribeUrl) {
        return AnnouncementEmail.of(value, fullName, baseUrl, unsubscribeUrl, phone);
    }

    private void fill(Announcement value, AnnouncementRequest form, String link) {
        String title = form.getTitle() == null ? "" : form.getTitle().strip().replaceAll("\\s+", " ");
        String body = form.getBody() == null ? "" : form.getBody().strip().replace("\r\n", "\n");
        String image = form.getImageUrl() == null ? "" : form.getImageUrl().strip();
        if (title.isEmpty() || title.length() > MAXIMUM_TITLE) {
            throw new InvalidAnnouncement("Tiêu đề cần từ 1 đến " + MAXIMUM_TITLE + " ký tự.");
        }
        if (body.isEmpty() || body.length() > MAXIMUM_BODY) {
            throw new InvalidAnnouncement("Nội dung cần từ 1 đến " + MAXIMUM_BODY + " ký tự.");
        }
        if (!image.isEmpty() && !isHttps(image)) {
            throw new InvalidAnnouncement("Ảnh phải là một địa chỉ bắt đầu bằng https://.");
        }
        if (!form.isOnWeb() && !form.isByEmail()) {
            throw new InvalidAnnouncement("Hãy chọn hiện trên web, gửi email hoặc cả hai.");
        }
        if (form.isOnWeb() && form.getWebUntil() != null && form.getWebUntil().isBefore(form.getSendAt() == null
                ? Vietnam.today() : form.getSendAt().toLocalDate())) {
            throw new InvalidAnnouncement("Ngày ngừng hiện trên web phải sau ngày gửi.");
        }
        if (form.getSendAt() != null && form.getSendAt().isAfter(Vietnam.now().plusYears(1))) {
            throw new InvalidAnnouncement("Chỉ hẹn gửi được trong vòng một năm.");
        }
        value.setKind(form.getKind() == null ? Kind.EVENT : form.getKind());
        value.setTitle(title);
        value.setBody(body);
        value.setImageUrl(image.isEmpty() ? null : image);
        value.setLinkPath(link);
        value.setOnWeb(form.isOnWeb());
        value.setWebUntil(form.isOnWeb() ? form.getWebUntil() : null);
        value.setByEmail(form.isByEmail());
        value.setAudience(!form.isByEmail() || form.getAudience() == Audience.ALL ? Audience.ALL : Audience.SELECTED);
        value.setSendAtUtc(form.getSendAt() == null ? null : form.getSendAt().atZone(Vietnam.ZONE).toInstant());
    }

    private String linkPath(String link) {
        if (link == null || link.isBlank()) return null;
        if (link.equals("schedule")) return "/booking";
        return movies.getCards().stream().filter(movie -> String.valueOf(movie.movieId()).equals(link)).findFirst()
                .map(movie -> "/movies/details/" + movie.movieId())
                .orElseThrow(() -> new InvalidAnnouncement("Phim được chọn không còn tồn tại."));
    }

    private static boolean isHttps(String value) {
        try {
            URI uri = new URI(value);
            return value.length() <= MAXIMUM_URL && "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null;
        } catch (java.net.URISyntaxException exception) {
            return false;
        }
    }
}
