package com.cinema.management.service.email;

import com.cinema.management.repository.booking.BookingRepository;
import com.cinema.management.service.booking.BookingPaid;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.concurrent.*;

/**
 * Emails the tickets of a paid order. It runs after the order is saved and on its own thread, so a slow or broken
 * mail server delays neither the payment nor the customer, who also finds the tickets on the profile page.
 */
@Component
public class TicketEmailSender {
    private static final Logger log = LoggerFactory.getLogger(TicketEmailSender.class);
    private static final int MAXIMUM_ATTEMPTS = 3;

    private final BookingRepository bookings;
    private final TransactionTemplate reading;
    private final EmailSender emails;
    private final String profileUrl;
    private final Duration retryAfter;
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("ticket-email").factory());

    public TicketEmailSender(BookingRepository bookings, PlatformTransactionManager transactions, EmailSender emails,
                             @Value("${cinema.public-base-url:http://localhost:8080}") String publicUrl,
                             @Value("${cinema.booking.ticket-email.retry-after:1m}") Duration retryAfter) {
        this.bookings = bookings;
        this.reading = new TransactionTemplate(transactions);
        this.reading.setReadOnly(true);
        this.emails = emails;
        this.profileUrl = publicUrl.replaceAll("/+$", "") + "/account/profile";
        this.retryAfter = retryAfter;
    }

    @TransactionalEventListener
    public void bookingPaid(BookingPaid order) {
        worker.execute(() -> send(order, 1));
    }

    private void send(BookingPaid order, int attempt) {
        try {
            TicketEmail email = reading.execute(status -> read(order));
            // Outside the transaction: the mail server must not keep a database connection waiting.
            if (email != null) emails.sendHtmlEmail(email.recipient(), email.subject(), email.html()).join();
        } catch (RuntimeException exception) {
            // Never the message itself: it can contain the address of the customer.
            Throwable cause = exception instanceof CompletionException && exception.getCause() != null
                    ? exception.getCause() : exception;
            log.warn("Could not email the tickets of booking {}, attempt {} of {} ({})", order.bookingId(), attempt,
                    MAXIMUM_ATTEMPTS, cause.getClass().getSimpleName());
            if (attempt < MAXIMUM_ATTEMPTS && !worker.isShutdown()) {
                worker.schedule(() -> send(order, attempt + 1), retryAfter.multipliedBy(attempt).toMillis(),
                        TimeUnit.MILLISECONDS);
            }
        }
    }

    private TicketEmail read(BookingPaid order) {
        var booking = bookings.findWithTicketsByIdAndUserId(order.bookingId(), order.userId()).orElse(null);
        if (booking == null || booking.getTickets().isEmpty() || booking.getUser().getEmail().isBlank()) return null;
        // The same managed Booking is returned; this fills in its combos.
        bookings.findWithCombosById(order.bookingId());
        return TicketEmail.of(booking, profileUrl);
    }

    /** Sends what is waiting before a restart, but does not wait for later attempts. */
    @PreDestroy
    void stop() throws InterruptedException {
        worker.getQueue().removeIf(task -> task instanceof Delayed later && later.getDelay(TimeUnit.MILLISECONDS) > 0);
        worker.shutdown();
        if (!worker.awaitTermination(10, TimeUnit.SECONDS)) worker.shutdownNow();
    }
}
