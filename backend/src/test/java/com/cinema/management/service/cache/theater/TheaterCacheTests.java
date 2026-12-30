package com.cinema.management.service.cache.theater;

import com.cinema.management.repository.movie.MovieGenreRepository;
import com.cinema.management.repository.movie.projection.MovieGenreName;
import com.cinema.management.repository.theater.SeatRepository;
import com.cinema.management.repository.theater.ShowtimeRepository;
import com.cinema.management.repository.theater.projection.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.concurrent.ConcurrentMapCache;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TheaterCacheTests {
    private final SeatRepository seats = mock(SeatRepository.class);
    private final MovieGenreRepository genres = mock(MovieGenreRepository.class);
    private final ShowtimeRepository showtimes = mock(ShowtimeRepository.class);
    private final Cache layouts = new ConcurrentMapCache("seat-layout");
    private final Cache bookings = new ConcurrentMapCache("booking-schedule");
    private final Cache movies = new ConcurrentMapCache("movie-schedule");
    private final SeatLayoutCache layout = new SeatLayoutCache(seats, layouts);
    private final ShowtimeCache schedules = new ShowtimeCache(showtimes, genres, seats, bookings, movies,
            new ConcurrentMapCache("booking-details"));
    private final LocalDate date = LocalDate.of(2026, 12, 5);

    @AfterEach
    void cleanup() {
        if (TransactionSynchronizationManager.isSynchronizationActive())
            TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.clear();
    }

    @Test
    void layoutCachesOnlyImmutableSeatAndPricingRowsAndSeparatesRooms() {
        when(seats.findLayoutWithPricing(1)).thenReturn(List.of(
                new SeatLayoutData(1, "A1", "Regular", BigDecimal.ONE),
                new SeatLayoutData(null, null, "Regular", BigDecimal.ONE)));
        assertEquals(2, layout.getLayout(1).size());
        assertThrows(UnsupportedOperationException.class, () -> layout.getLayout(1).clear());
        assertTrue(layout.getLayout(2).isEmpty());
        assertTrue(layout.getLayout(2).isEmpty());
        verify(seats).findLayoutWithPricing(1);
        verify(seats).findLayoutWithPricing(2);
        verifyNoMoreInteractions(seats);
        layout.evictAfterCommit(1);
        layout.getLayout(1);
        verify(seats, times(2)).findLayoutWithPricing(1);
        layout.evictAllAfterCommit();
        assertNull(layouts.get(2));
    }

    @Test
    void bookingKeyReusesDatesAcrossRequestsButFiltersPastShowtimesAndPreservesMovie() {
        var at = date.atTime(12, 0);
        when(showtimes.findBookingSchedule(eq(1), eq(date), eq(date.plusDays(13)), any()))
                .thenReturn(List.of(row(1, 10)));
        assertEquals(10, schedules.getBookingSchedule(1, date, date.plusDays(13), at).getFirst().showtimeId());
        assertEquals(10, schedules.getBookingSchedule(1, date, date.plusDays(13), at.plusSeconds(1))
                .getFirst().showtimeId());
        var after = schedules.getBookingSchedule(1, date, date.plusDays(13), at.plusHours(2));
        assertEquals("Movie 1", after.getFirst().title());
        assertNull(after.getFirst().showtimeId(), "Existing filtered movie must not become a 404");
        verify(showtimes).findBookingSchedule(1, date, date.plusDays(13), at);

        when(showtimes.findBookingSchedule(isNull(), eq(date), eq(date.plusDays(13)), any()))
                .thenReturn(List.of(row(1, 10)));
        schedules.getBookingSchedule(null, date, date.plusDays(13), at);
        assertTrue(schedules.getBookingSchedule(null, date, date.plusDays(13), at.plusHours(2)).isEmpty());
    }

    @Test
    void detailCacheSeparatesMovieAndDateWindowAndCachesEmptyResults() {
        when(showtimes.findMovieSchedule(1, date, date.plusDays(7))).thenReturn(List.of(
                new MovieShowtimeData(10, date, date.atTime(13, 0), "Hall")));
        assertEquals(1, schedules.getMovieSchedule(1, date, date.plusDays(7)).size());
        schedules.getMovieSchedule(1, date, date.plusDays(7));
        assertTrue(schedules.getMovieSchedule(2, date, date.plusDays(7)).isEmpty());
        schedules.getMovieSchedule(2, date, date.plusDays(7));
        schedules.getMovieSchedule(1, date.plusDays(1), date.plusDays(8));
        verify(showtimes).findMovieSchedule(1, date, date.plusDays(7));
        verify(showtimes).findMovieSchedule(2, date, date.plusDays(7));
        verify(showtimes).findMovieSchedule(1, date.plusDays(1), date.plusDays(8));
    }

    @Test
    void rollbackKeepsBothScheduleCachesAndCommitClearsEveryFilter() {
        warm();
        beginWrite();
        schedules.evictAllAfterCommit();
        assertNotNull(bookings.get("all:" + date + ":" + date.plusDays(13)));
        assertNotNull(movies.get("1:" + date + ":" + date.plusDays(7)));
        // A rollback executes no afterCommit callbacks.
        cleanup();
        verify(showtimes).findMovieSchedule(1, date, date.plusDays(7));
        verify(showtimes).findBookingSchedule(null, date, date.plusDays(13), date.atStartOfDay());
        schedules.getMovieSchedule(1, date, date.plusDays(7));
        verifyNoMoreInteractions(showtimes);
        beginWrite();
        schedules.evictAllAfterCommit();
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertNull(movies.get("1:" + date + ":" + date.plusDays(7)));
        assertNull(bookings.get("all:" + date + ":" + date.plusDays(13)));
    }

    @Test
    void writingTransactionDoesNotReadOrPublishSharedLayoutOrSchedule() {
        warm();
        layout.getLayout(1);
        beginWrite();
        when(seats.findLayoutWithPricing(1)).thenReturn(List.of(new SeatLayoutData(99, "New", "VIP", BigDecimal.TEN)));
        assertEquals(99, layout.getLayout(1).getFirst().seatId());
        schedules.getMovieSchedule(1, date, date.plusDays(7));
        cleanup();
        assertTrue(layout.getLayout(1).isEmpty());
        verify(showtimes, times(2)).findMovieSchedule(1, date, date.plusDays(7));
        verify(showtimes).findBookingSchedule(null, date, date.plusDays(13), date.atStartOfDay());
        schedules.getMovieSchedule(1, date, date.plusDays(7));
        verifyNoMoreInteractions(showtimes);
    }

    @Test
    void redisFailuresFallBackForEveryStoreAndInvalidationDoesNotFailDatabaseWrite() {
        Cache broken = mock(Cache.class);
        when(broken.get(any(), any(Class.class))).thenThrow(new DataAccessResourceFailureException("offline"));
        doThrow(new DataAccessResourceFailureException("offline")).when(broken).clear();
        doThrow(new DataAccessResourceFailureException("offline")).when(broken).evict(any());
        assertTrue(new SeatLayoutCache(seats, broken).getLayout(1).isEmpty());
        new SeatLayoutCache(seats, broken).evictAfterCommit(1);
        var fallback = new ShowtimeCache(showtimes, genres, seats, broken, broken, broken);
        assertTrue(fallback.getMovieSchedule(1, date, date.plusDays(7)).isEmpty());
        assertTrue(fallback.getBookingSchedule(null, date, date.plusDays(13), date.atStartOfDay()).isEmpty());
        assertDoesNotThrow(fallback::evictAllAfterCommit);
    }

    private void warm() {
        schedules.getMovieSchedule(1, date, date.plusDays(7));
        schedules.getBookingSchedule(null, date, date.plusDays(13), date.atStartOfDay());
    }

    @Test
    void redisWriteFailureStillReturnsTheLoadedLayout() {
        Cache broken = mock(Cache.class);
        doThrow(new DataAccessResourceFailureException("offline")).when(broken).put(any(), any());
        when(seats.findLayoutWithPricing(1)).thenReturn(List.of(new SeatLayoutData(1, "A1", "Regular", BigDecimal.ONE)));
        assertEquals("A1", new SeatLayoutCache(seats, broken).getLayout(1).getFirst().seatCode());
        verify(seats).findLayoutWithPricing(1);
    }

    private void beginWrite() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
    }

    private BookingScheduleData row(int movieId, int showtimeId) {
        return new BookingScheduleData(movieId, "Movie " + movieId, "/poster.jpg", (short) 100, "P", "Vietnamese",
                showtimeId, date, date.atTime(13, 0), 1, "Hall");
    }
}
