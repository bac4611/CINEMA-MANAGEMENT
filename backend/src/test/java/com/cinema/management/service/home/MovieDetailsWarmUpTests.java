package com.cinema.management.service.home;

import com.cinema.management.model.viewmodel.home.MovieViewModel;
import com.cinema.management.service.booking.BookingService;
import com.cinema.management.service.cache.CacheRefresher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class MovieDetailsWarmUpTests {
    private final HomeService home = mock(HomeService.class);
    private final BookingService bookings = mock(BookingService.class);
    private final CacheRefresher refresher = new CacheRefresher(mock(PlatformTransactionManager.class), Duration.ZERO);
    private final MovieDetailsWarmUp warmUp = new MovieDetailsWarmUp(home, bookings, refresher);

    @AfterEach
    void stop() { refresher.destroy(); }

    @Test
    void everyMovieIsOpenedOnceStartingWithTheNewest() {
        when(home.getHomeMovies()).thenReturn(List.of(movie(1, null), movie(2, LocalDate.of(2026, 1, 1)),
                movie(3, LocalDate.of(2026, 12, 1))));
        warmUp.warmUp();
        var order = inOrder(home);
        order.verify(home).getMovieDetails(3);
        order.verify(home).getMovieDetails(2);
        order.verify(home).getMovieDetails(1);
        order.verifyNoMoreInteractions();
    }

    @Test
    void theScheduleIsOpenedTooAndItsFailureDoesNotKeepTheMovies() {
        when(home.getHomeMovies()).thenReturn(List.of(movie(1, null)));
        when(bookings.getSchedule(null, null)).thenThrow(new IllegalStateException("broken"));
        warmUp.warmUp();
        verify(bookings).getSchedule(null, null);
        verify(home).getMovieDetails(1);
    }

    @Test
    void aLargeCatalogIsLimited() {
        when(home.getHomeMovies()).thenReturn(IntStream.range(0, 500)
                .mapToObj(id -> movie(id, LocalDate.of(2026, 1, 1))).toList());
        warmUp.warmUp();
        verify(home, times(MovieDetailsWarmUp.MAXIMUM_MOVIES)).getMovieDetails(anyInt());
    }

    @Test
    void oneBrokenMovieDoesNotKeepTheOthersButAnUnreachableDatabaseEndsTheRound() {
        when(home.getHomeMovies()).thenReturn(IntStream.rangeClosed(1, 9)
                .mapToObj(id -> movie(id, LocalDate.of(2026, 1, 1))).toList());
        when(home.getMovieDetails(1)).thenThrow(new IllegalStateException("broken"));
        warmUp.warmUp();
        verify(home, times(9)).getMovieDetails(anyInt());

        clearInvocations(home);
        when(home.getMovieDetails(anyInt())).thenThrow(new IllegalStateException("offline"));
        warmUp.warmUp();
        verify(home, times(3)).getMovieDetails(anyInt());

        when(home.getHomeMovies()).thenThrow(new IllegalStateException("offline"));
        assertDoesNotThrow(warmUp::warmUp);
    }

    @Test
    void theSchedulerNeverWaitsAndRoundsDoNotOverlap() throws Exception {
        var started = new CountDownLatch(1); var release = new CountDownLatch(1); var finished = new CountDownLatch(1);
        when(home.getHomeMovies()).thenAnswer(slow -> {
            started.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return List.of();
        }).thenAnswer(next -> { finished.countDown(); return List.of(); });
        warmUp.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        warmUp.start();
        verify(home, times(1)).getHomeMovies();
        release.countDown();
        for (int i = 0; i < 250 && finished.getCount() > 0; i++) { warmUp.start(); Thread.sleep(20); }
        assertEquals(0, finished.getCount(), "The next round runs once the previous one is over");
    }

    @Test
    void itStartsWithTheApplicationAndCanBeSwitchedOff() {
        when(home.getHomeMovies()).thenReturn(List.of(movie(1, null)));
        var context = new ApplicationContextRunner().withUserConfiguration(MovieDetailsWarmUp.class)
                .withBean(HomeService.class, () -> home)
                .withBean(BookingService.class, () -> bookings).withBean(CacheRefresher.class,
                        () -> new CacheRefresher(mock(PlatformTransactionManager.class), Duration.ZERO));
        context.withPropertyValues("cinema.cache.warm-up.enabled=false")
                .run(off -> assertFalse(off.containsBean("movieDetailsWarmUp")));
        verifyNoInteractions(home);
        context.withPropertyValues("cinema.cache.warm-up.interval=5m").run(on -> {
            assertNull(on.getStartupFailure());
            verify(home, timeout(5000)).getMovieDetails(1);
        });
    }

    private static MovieViewModel movie(int id, LocalDate released) {
        var movie = new MovieViewModel();
        movie.setMovieId(id);
        movie.setReleaseDate(released);
        return movie;
    }
}
