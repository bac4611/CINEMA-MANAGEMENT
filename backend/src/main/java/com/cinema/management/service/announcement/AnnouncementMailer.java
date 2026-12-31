package com.cinema.management.service.announcement;

import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.announcement.Announcement;
import com.cinema.management.model.entity.announcement.Announcement.Status;
import com.cinema.management.repository.account.UserRepository;
import com.cinema.management.repository.announcement.*;
import com.cinema.management.repository.announcement.AnnouncementRecipientRepository.NextEmail;
import com.cinema.management.service.announcement.MarketingConsentService.ConsentWithdrawn;
import com.cinema.management.service.email.AnnouncementEmail;
import com.cinema.management.service.email.EmailSender;
import com.cinema.management.util.Vietnam;
import jakarta.annotation.PreDestroy;
import jakarta.mail.MessagingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Limit;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Publishes announcements when they are due and sends their emails slowly in the background, on its own thread, so that
 * tickets and password emails are never kept waiting and the daily limit of the mail account is not used up.
 */
@Component
public class AnnouncementMailer {
    private static final Logger log = LoggerFactory.getLogger(AnnouncementMailer.class);
    private static final Duration INTERRUPTED = Duration.ofMinutes(10);
    private static final Duration PAUSE = Duration.ofHours(1);
    /** Answers with a code of 400 to 499, and those of mail accounts that have reached their limit. */
    private static final Pattern REFUSED_FOR_NOW = Pattern.compile("(?im)^\\s*4\\d\\d[ -]|\\b(limit|quota|rate)\\b|5\\.4\\.5");

    private final AnnouncementRepository announcements;
    private final AnnouncementRecipientRepository recipients;
    private final UserRepository users;
    private final AnnouncementService service;
    private final AnnouncementBoard board;
    private final AnnouncementTables tables;
    private final EmailSender emails;
    private final TransactionTemplate transaction;
    private volatile Instant pausedUntil = Instant.EPOCH;
    private final boolean enabled;
    private final int perMinute;
    private final int perDay;
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("announcements").factory());

    public AnnouncementMailer(AnnouncementRepository announcements, AnnouncementRecipientRepository recipients,
                              UserRepository users, AnnouncementService service, AnnouncementBoard board,
                              AnnouncementTables tables, EmailSender emails, PlatformTransactionManager transactions,
                              @Value("${cinema.announcements.enabled:true}") boolean enabled,
                              @Value("${cinema.announcements.emails-per-minute:20}") int perMinute,
                              @Value("${cinema.announcements.emails-per-day:300}") int perDay) {
        this.announcements = announcements;
        this.recipients = recipients;
        this.users = users;
        this.service = service;
        this.board = board;
        this.tables = tables;
        this.emails = emails;
        this.transaction = new TransactionTemplate(transactions);
        this.enabled = enabled;
        this.perMinute = perMinute;
        this.perDay = perDay;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (enabled) worker.scheduleWithFixedDelay(this::runSafely, 5, 60, TimeUnit.SECONDS);
    }

    /** Called after the admin pressed "send", so that nobody waits for the next minute. */
    public void wakeUp() {
        if (enabled && !worker.isShutdown()) worker.execute(this::runSafely);
    }

    private void runSafely() {
        try {
            run();
        } catch (RuntimeException exception) {
            log.warn("Announcements will be tried again in a minute ({})", exception.getClass().getSimpleName());
        }
    }

    void run() {
        if (!tables.isPresent()) return;
        Instant now = Instant.now();
        inTransaction(() -> recipients.failInterrupted(now.minus(INTERRUPTED), now));
        for (int id : announcements.findDueIds(now)) publish(id, now);
        sendNext();
        for (int id : announcements.findFinishedIds()) {
            inTransaction(() -> announcements.changeStatus(id, List.of(Status.SENDING), Status.DONE));
        }
    }

    /** Only one server gets to change the status, and the list of recipients is saved together with it. */
    private void publish(int id, Instant now) {
        Integer count = inTransaction(() -> {
            Announcement value = announcements.findById(id).orElseThrow();
            boolean byEmail = value.isByEmail(), chosen = value.getAudience() == Announcement.Audience.SELECTED;
            if (announcements.publish(id, byEmail ? Status.SENDING : Status.DONE, now) == 0) return null;
            return !byEmail ? 0 : chosen ? recipients.findUserIds(id).size() : recipients.enqueue(id, now);
        });
        if (count == null) return;
        board.refresh();
        log.info("Announcement {} published, {} emails to send", id, count);
    }

    private void sendNext() {
        if (Instant.now().isBefore(pausedUntil)) return;
        long today = recipients.countSentSince(Instant.now().minus(Duration.ofDays(1)));
        int limit = (int) Math.min(perMinute, perDay - today);
        if (limit <= 0) return;
        Map<Integer, Announcement> texts = new HashMap<>();
        for (NextEmail next : recipients.findNext(Limit.of(limit))) {
            if (Thread.currentThread().isInterrupted()) return;
            if (!next.allowed()) {
                change(next, "PENDING", "SKIPPED");
                continue;
            }
            Announcement text = texts.computeIfAbsent(next.announcementId(), id -> announcements.findById(id).orElseThrow());
            // Marked before sending: after a crash an email is rather lost than sent twice.
            if (inTransaction(() -> recipients.claim(next.announcementId(), next.userId(), Instant.now())) == 0) continue;
            try {
                AnnouncementEmail email = service.email(text, next.fullName(), next.userId());
                emails.sendHtmlEmail(next.email(), email.subject(), email.html(), email.headers()).join();
                change(next, "SENDING", "SENT");
            } catch (RuntimeException exception) {
                boolean refused = isRefusedForNow(exception), notSent = refused || isUnreachable(exception);
                change(next, "SENDING", notSent ? "PENDING" : "FAILED");
                if (refused) pausedUntil = Instant.now().plus(PAUSE);
                // Never the message: it can contain the address of the customer.
                log.warn("Announcement {} could not be sent to user {} ({})", next.announcementId(), next.userId(),
                        cause(exception).getClass().getSimpleName());
                if (notSent) return;
            }
        }
    }

    /** The mail server was not reached or refused the account, so nothing has been sent and it can be tried again. */
    private static boolean isUnreachable(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof MailAuthenticationException || cause instanceof ConnectException
                    || cause instanceof UnknownHostException || cause instanceof IllegalStateException
                    || cause.getClass().getSimpleName().equals("MailConnectException")) return true;
        }
        return false;
    }

    /** Trying the next customer would fail in the same way and use up the whole list. */
    private static boolean isRefusedForNow(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof MailSendException failed) {
                for (Exception detail : failed.getMessageExceptions()) if (isRefusedForNow(detail)) return true;
            } else if (cause instanceof MessagingException && cause.getMessage() != null
                    && REFUSED_FOR_NOW.matcher(cause.getMessage()).find()) {
                return true;
            }
        }
        return false;
    }

    private static Throwable cause(Throwable exception) {
        return exception instanceof CompletionException && exception.getCause() != null ? exception.getCause() : exception;
    }

    private int change(NextEmail email, String from, String to) {
        return inTransaction(() -> recipients.change(email.announcementId(), email.userId(), from, to, Instant.now()));
    }

    private <T> T inTransaction(Supplier<T> work) { return transaction.execute(status -> work.get()); }

    /** The confirmation that the decree asks for; it is sent once and contains no advertising. */
    @TransactionalEventListener
    public void consentWithdrawn(ConsentWithdrawn withdrawn) {
        worker.execute(() -> {
            try {
                User user = users.findById(withdrawn.userId()).orElseThrow();
                AnnouncementEmail email = AnnouncementEmail.unsubscribed(user.getFullName(), Vietnam.moment(withdrawn.at()));
                emails.sendHtmlEmail(user.getEmail(), email.subject(), email.html()).join();
            } catch (RuntimeException exception) {
                log.warn("Could not confirm the refusal of user {} ({})", withdrawn.userId(),
                        cause(exception).getClass().getSimpleName());
            }
        });
    }

    @PreDestroy
    void stop() throws InterruptedException {
        worker.shutdownNow();
        worker.awaitTermination(10, TimeUnit.SECONDS);
    }
}
