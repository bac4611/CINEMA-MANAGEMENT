package com.cinema.management.service.cache.theater;

import com.cinema.management.repository.movie.MovieGenreRepository;
import com.cinema.management.repository.theater.SeatRepository;
import com.cinema.management.repository.theater.ShowtimeRepository;
import com.cinema.management.repository.theater.projection.BookingScheduleData;
import com.cinema.management.repository.theater.projection.IdCount;
import com.cinema.management.repository.theater.projection.MovieShowtimeData;
import com.cinema.management.service.cache.PublicReadCache;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.Cache;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class ShowtimeCache {
    private final ShowtimeRepository showtimes;
    private final MovieGenreRepository movieGenres;
    private final SeatRepository seats;
    private final PublicReadCache<BookingSnapshot> booking;
    private final PublicReadCache<MovieSnapshot> movie;
    private final PublicReadCache<DetailsSnapshot> details;

    public ShowtimeCache(ShowtimeRepository showtimes, MovieGenreRepository movieGenres, SeatRepository seats,
                         @Qualifier("bookingScheduleStore") Cache bookingStore,
                         @Qualifier("movieScheduleStore") Cache movieStore,
                         @Qualifier("bookingDetailsStore") Cache detailsStore) {
        this.showtimes = showtimes;
        this.movieGenres = movieGenres;
        this.seats = seats;
        this.booking = new PublicReadCache<>(bookingStore, BookingSnapshot.class);
        this.movie = new PublicReadCache<>(movieStore, MovieSnapshot.class);
        this.details = new PublicReadCache<>(detailsStore, DetailsSnapshot.class);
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

    /** Genres and room sizes shown next to the schedule. Unlike availability, they change only with staff edits. */
    @Transactional(readOnly = true)
    public DetailsSnapshot getBookingDetails(List<Integer> movieIds, List<Integer> roomIds) {
        // Keyed by exactly what is shown, so a schedule refreshed meanwhile never misses a movie or room.
        List<Integer> movieKey = movieIds.stream().sorted().toList(), roomKey = roomIds.stream().sorted().toList();
        return details.get(movieKey + ":" + roomKey, () -> {
            Map<Integer, String> genres = new HashMap<>();
            movieGenres.findNamesByMovieIds(movieIds).forEach(genre ->
                    genres.merge(genre.movieId(), genre.name(), (left, right) -> left + ", " + right));
            return new DetailsSnapshot(genres, seats.countSeatsByRoomIds(roomIds).stream()
                    .collect(Collectors.toMap(IdCount::id, IdCount::count)));
        });
    }

    /** Schedule edits and movie metadata changes can affect multiple filtered/date keys. */
    public void evictAllAfterCommit() {
        booking.clearAfterCommit();
        movie.clearAfterCommit();
        details.clearAfterCommit();
    }

    public record BookingSnapshot(List<BookingScheduleData> rows) {
        public BookingSnapshot { rows = List.copyOf(rows); }
    }
    public record DetailsSnapshot(Map<Integer, String> genres, Map<Integer, Long> roomSeats) {
        public DetailsSnapshot { genres = Map.copyOf(genres); roomSeats = Map.copyOf(roomSeats); }
    }
    public record MovieSnapshot(List<MovieShowtimeData> rows) {
        public MovieSnapshot { rows = List.copyOf(rows); }
    }
}
