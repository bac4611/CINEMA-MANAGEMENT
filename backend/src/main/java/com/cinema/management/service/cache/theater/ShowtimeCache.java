package com.cinema.management.service.cache.theater;

import com.cinema.management.repository.theater.ShowtimeRepository;
import com.cinema.management.repository.theater.projection.BookingScheduleData;
import com.cinema.management.repository.theater.projection.MovieShowtimeData;
import com.cinema.management.service.cache.PublicReadCache;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.Cache;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class ShowtimeCache {
    private final ShowtimeRepository showtimes;
    private final PublicReadCache<BookingSnapshot> booking;
    private final PublicReadCache<MovieSnapshot> movie;

    public ShowtimeCache(ShowtimeRepository showtimes,
                         @Qualifier("bookingScheduleStore") Cache bookingStore,
                         @Qualifier("movieScheduleStore") Cache movieStore) {
        this.showtimes = showtimes;
        this.booking = new PublicReadCache<>(bookingStore, BookingSnapshot.class);
        this.movie = new PublicReadCache<>(movieStore, MovieSnapshot.class);
    }

    @Transactional(readOnly = true)
    public List<BookingScheduleData> getBookingSchedule(Integer movieId, LocalDate from, LocalDate until,
                                                       LocalDateTime now) {
        // Never key by the per-request timestamp. Query only display data, not availability.
        String key = (movieId == null ? "all" : movieId) + ":" + from + ":" + until;
        List<BookingScheduleData> rows = booking.get(key, () -> new BookingSnapshot(
                showtimes.findBookingSchedule(movieId, from, until, now))).rows();
        List<BookingScheduleData> future = rows.stream()
                .filter(row -> row.showtimeId() == null || !row.startTime().isBefore(now)).toList();
        // Preserve the filtered movie even after its last showtime passes while cached.
        if (movieId != null && future.isEmpty() && !rows.isEmpty()) {
            BookingScheduleData row = rows.getFirst();
            return List.of(new BookingScheduleData(row.movieId(), row.title(), row.posterUrl(), row.duration(),
                    row.ageRating(), row.languageName(), null, null, null, null, null));
        }
        return future;
    }

    @Transactional(readOnly = true)
    public List<MovieShowtimeData> getMovieSchedule(int movieId, LocalDate from, LocalDate until) {
        return movie.get(movieId + ":" + from + ":" + until, () -> new MovieSnapshot(
                showtimes.findMovieSchedule(movieId, from, until))).rows();
    }

    /** Schedule edits and movie metadata changes can affect multiple filtered/date keys. */
    public void evictAllAfterCommit() {
        booking.clearAfterCommit();
        movie.clearAfterCommit();
    }

    public record BookingSnapshot(List<BookingScheduleData> rows) {
        public BookingSnapshot { rows = List.copyOf(rows); }
    }
    public record MovieSnapshot(List<MovieShowtimeData> rows) {
        public MovieSnapshot { rows = List.copyOf(rows); }
    }
}
