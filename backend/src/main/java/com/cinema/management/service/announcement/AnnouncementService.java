package com.cinema.management.service.announcement;

import com.cinema.management.model.dto.request.AnnouncementRequest;
import com.cinema.management.model.entity.announcement.Announcement;
import com.cinema.management.model.entity.announcement.Announcement.Audience;
import com.cinema.management.model.entity.announcement.Announcement.Kind;
import com.cinema.management.model.entity.announcement.Announcement.Status;
import com.cinema.management.repository.account.UserRepository;
import com.cinema.management.repository.announcement.*;
import com.cinema.management.repository.announcement.AnnouncementRecipientRepository.Account;
import com.cinema.management.repository.announcement.AnnouncementRecipientRepository.StatusCount;
import com.cinema.management.service.cache.movie.MovieCatalogCache;
import com.cinema.management.service.email.AnnouncementEmail;
import com.cinema.management.service.email.EmailSender;
import com.cinema.management.util.Vietnam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    private final AnnouncementRepository announcements;
    private final AnnouncementRecipientRepository recipients;
    private final UserRepository users;
    private final MovieCatalogCache movies;
    private final AnnouncementBoard board;
    private final AnnouncementTables tables;
    private final MarketingConsentService consents;
    private final EmailSender emails;
    private final String baseUrl;
    private final String phone;

    public AnnouncementService(AnnouncementRepository announcements, AnnouncementRecipientRepository recipients,
                               UserRepository users, MovieCatalogCache movies, AnnouncementBoard board,
                               AnnouncementTables tables, MarketingConsentService consents, EmailSender emails,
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

    @Transactional(readOnly = true)
    public List<HistoryItem> history() {
        List<Announcement> latest = announcements.findAllByOrderByAnnouncementIdDesc(HISTORY);
        if (latest.isEmpty()) return List.of();
        Map<Integer, Map<String, Long>> counts = recipients.countByStatus(latest.stream().map(Announcement::getAnnouncementId).toList())
                .stream().collect(Collectors.groupingBy(StatusCount::announcementId,
                        Collectors.toMap(StatusCount::status, StatusCount::count)));
        return latest.stream().map(item -> {
            Map<String, Long> own = counts.getOrDefault(item.getAnnouncementId(), Map.of());
            Instant time = item.getPublishedAtUtc() != null ? item.getPublishedAtUtc()
                    : item.getSendAtUtc() != null ? item.getSendAtUtc() : item.getCreatedAtUtc();
            return new HistoryItem(item.getAnnouncementId(), item.getTitle(), item.getKind() == Kind.EVENT, Vietnam.moment(time),
                    item.isOnWeb(), item.isByEmail(), own.values().stream().mapToLong(Long::longValue).sum(),
                    own.getOrDefault("SENT", 0L), own.getOrDefault("FAILED", 0L), own.getOrDefault("SKIPPED", 0L), item.getStatus());
        }).toList();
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

    @Transactional
    public int save(AnnouncementRequest form, int adminId) {
        Announcement value = form.getId() == null ? new Announcement() : announcements.findById(form.getId())
                .filter(found -> found.getStatus() == Status.DRAFT)
                .orElseThrow(() -> new InvalidAnnouncement("Thông báo này đã được gửi nên không sửa được nữa."));
        fill(value, form);
        List<Integer> chosen = value.isByEmail() && value.getAudience() == Audience.SELECTED ? chosen(form) : List.of();
        Instant now = Instant.now();
        if (value.getCreatedAtUtc() == null) {
            value.setCreatedAtUtc(now);
            value.setCreatedBy(users.getReferenceById(adminId));
        }
        int id = announcements.save(value).getAnnouncementId();
        recipients.clear(id);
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
        fill(value, form);
        return email(value, fullName, baseUrl + "/email/unsubscribe");
    }

    public void sendTest(AnnouncementRequest form, String fullName, String recipient) {
        AnnouncementEmail email = preview(form, fullName);
        emails.sendHtmlEmail(recipient, "[Gửi thử] " + email.subject(), email.html()).join();
    }

    @Transactional(readOnly = true)
    public Optional<Review> review(int id) {
        Instant now = Instant.now();
        return announcements.findById(id).filter(value -> value.getStatus() == Status.DRAFT)
                .map(value -> new Review(id, value.getTitle(), value.getKind() == Kind.EVENT, value.isOnWeb(), value.isByEmail(),
                        value.isByEmail() ? recipients.countEligible(id) : 0, value.isByEmail() ? recipients.countUnconfirmed(id) : 0,
                        value.isByEmail() && value.getKind() == Kind.EVENT ? recipients.countSaturated(id, time(value, now).minus(Duration.ofDays(1)),
                                ADVERTISING_PER_PERSON) : 0,
                        value.getSendAtUtc() == null || !value.getSendAtUtc().isAfter(now) ? null
                                : Vietnam.moment(value.getSendAtUtc())));
    }

    /** Hands a draft over to the mailer. Pressing the button twice sends it once. */
    @Transactional
    public void send(int id) {
        Announcement value = announcements.findById(id).filter(found -> found.getStatus() == Status.DRAFT)
                .orElseThrow(() -> new InvalidAnnouncement("Thông báo này đã được gửi hoặc không còn tồn tại."));
        if (value.isByEmail() && recipients.countEligible(id) == 0) throw nobody();
        Instant now = Instant.now();
        Instant time = time(value, now);
        if (value.isByEmail() && value.getKind() == Kind.EVENT && announcements.countAdvertising(id,
                time.minus(Duration.ofDays(1)), time.plus(Duration.ofDays(1))) >= ADVERTISING_PER_DAY) {
            throw new InvalidAnnouncement("Đã có " + ADVERTISING_PER_DAY
                    + " email sự kiện trong 24 giờ quanh thời điểm này. Hãy chọn ngày khác.");
        }
        value.setSendAtUtc(time);
        announcements.saveAndFlush(value);
        if (announcements.changeStatus(id, List.of(Status.DRAFT), Status.SCHEDULED) == 0) {
            throw new InvalidAnnouncement("Thông báo này đã được gửi.");
        }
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

    private void fill(Announcement value, AnnouncementRequest form) {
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
        value.setLinkPath(linkPath(form.getLink()));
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
