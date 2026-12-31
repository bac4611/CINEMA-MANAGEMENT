package com.cinema.management.service.home;

import com.cinema.management.model.viewmodel.home.MovieViewModel;
import com.cinema.management.service.booking.BookingService;
import com.cinema.management.service.cache.CacheRefresher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Opens the schedule and every movie page once after a start and again every few minutes, so that no visitor is the
 * first one.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "cinema.cache.warm-up.enabled", havingValue = "true", matchIfMissing = true)
public class MovieDetailsWarmUp {
    private static final Logger log = LoggerFactory.getLogger(MovieDetailsWarmUp.class);
    /** The newest ones; older movies are still loaded when somebody opens them. */
    static final int MAXIMUM_MOVIES = 100;
    private static final int MAXIMUM_FAILURES = 3;

    private final HomeService home;
    private final BookingService bookings;
    private final CacheRefresher refresher;
    private final AtomicBoolean running = new AtomicBoolean();

    public MovieDetailsWarmUp(HomeService home, BookingService bookings, CacheRefresher refresher) {
        this.home = home;
        this.bookings = bookings;
        this.refresher = refresher;
    }

    // Only handed over here: the scheduler thread is needed for releasing expired seats.
    @Scheduled(initialDelay = 0, fixedDelayString = "${cinema.cache.warm-up.interval:5m}")
    public void start() {
        if (!running.compareAndSet(false, true)) return;
        try {
            refresher.execute(() -> {
                try {
                    warmUp();
                } finally {
                    running.set(false);
                }
            });
        } catch (RejectedExecutionException busy) {
            running.set(false);
        }
    }

    /** One movie after the other, using a single database connection. */
    void warmUp() {
        try {
            bookings.getSchedule(null, null);
        } catch (RuntimeException exception) {
            log.warn("Could not prepare the schedule ({})", exception.getClass().getSimpleName());
        }
        int failures = 0;
        for (int movieId : movieIds()) {
            if (Thread.currentThread().isInterrupted()) return;
            try {
                home.getMovieDetails(movieId);
            } catch (RuntimeException exception) {
                log.warn("Could not prepare movie {} ({})", movieId, exception.getClass().getSimpleName());
                if (++failures == MAXIMUM_FAILURES) return;
            }
        }
    }

    private List<Integer> movieIds() {
        try {
            return home.getHomeMovies().stream()
                    .sorted(Comparator.comparing(MovieViewModel::getReleaseDate,
                            Comparator.nullsLast(Comparator.reverseOrder())))
                    .limit(MAXIMUM_MOVIES).map(MovieViewModel::getMovieId).toList();
        } catch (RuntimeException exception) {
            log.warn("Could not list the movies to prepare ({})", exception.getClass().getSimpleName());
            return List.of();
        }
    }
}
