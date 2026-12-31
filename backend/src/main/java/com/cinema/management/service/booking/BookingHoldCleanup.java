package com.cinema.management.service.booking;

import com.cinema.management.repository.booking.BookingHoldRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Gives back the seats and combos of customers who left without finishing or cancelling. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "cinema.booking.hold-cleanup.enabled", havingValue = "true", matchIfMissing = true)
public class BookingHoldCleanup {
    private static final Logger log = LoggerFactory.getLogger(BookingHoldCleanup.class);
    /** Leaves a payment that arrives at the last moment to finish without competing for the same rows. */
    private static final Duration GRACE = Duration.ofMinutes(1);
    private static final Limit BATCH = Limit.of(100);

    private final BookingHoldRepository holds;
    private final BookingService bookings;

    public BookingHoldCleanup(BookingHoldRepository holds, BookingService bookings) {
        this.holds = holds;
        this.bookings = bookings;
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1M")
    public void releaseExpiredHolds() {
        for (UUID holdId : holds.findOpenIdsExpiredBefore(Instant.now().minus(GRACE), BATCH)) {
            try {
                bookings.expireHold(holdId);
            } catch (RuntimeException exception) {
                // One hold that cannot be released must not keep the others.
                log.warn("Could not release expired hold {}", holdId, exception);
            }
        }
    }
}
