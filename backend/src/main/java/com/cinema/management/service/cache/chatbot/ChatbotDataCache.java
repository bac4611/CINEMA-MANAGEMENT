package com.cinema.management.service.cache.chatbot;

import com.cinema.management.repository.movie.MovieGenreRepository;
import com.cinema.management.repository.movie.MovieRepository;
import com.cinema.management.repository.theater.ShowtimeRepository;
import com.cinema.management.repository.theater.projection.ChatbotShowtimeData;
import com.cinema.management.service.cache.PublicReadCache;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.Cache;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/** Public source data only. Predictions, user preferences and replies are never cached. */
@Service
public class ChatbotDataCache {
    private static final String KEY = "all";
    private static final int BATCH_SIZE = 1000;
    private final MovieRepository movies;
    private final MovieGenreRepository genres;
    private final ShowtimeRepository showtimes;
    private final PublicReadCache<MetadataSnapshot> metadata;
    private final PublicReadCache<ShowtimeSnapshot> schedule;

    public ChatbotDataCache(MovieRepository movies, MovieGenreRepository genres, ShowtimeRepository showtimes,
                            @Qualifier("chatbotMoviesStore") Cache movieStore,
                            @Qualifier("chatbotShowtimesStore") Cache showtimeStore) {
        this.movies = movies;
        this.genres = genres;
        this.showtimes = showtimes;
        this.metadata = new PublicReadCache<>(movieStore, MetadataSnapshot.class);
        this.schedule = new PublicReadCache<>(showtimeStore, ShowtimeSnapshot.class);
    }

    @Transactional(readOnly = true)
    public List<MovieSnapshot> getMovies() {
        return metadata.get(KEY, this::loadMovies).movies();
    }

    @Transactional(readOnly = true)
    public List<ChatbotShowtimeData> getShowtimes() {
        return schedule.get(KEY, () -> new ShowtimeSnapshot(showtimes.findChatbotShowtimes())).rows();
    }

    public void evictAllAfterCommit() {
        metadata.evictAfterCommit(KEY);
        evictShowtimesAfterCommit();
    }

    public void evictShowtimesAfterCommit() { schedule.evictAfterCommit(KEY); }

    private MetadataSnapshot loadMovies() {
        var rows = movies.findChatbotMovieData();
        if (rows.isEmpty()) return new MetadataSnapshot(List.of());
        List<Integer> ids = rows.stream().map(row -> row.movieId()).toList();
        Map<Integer, List<String>> names = new HashMap<>();
        for (int offset = 0; offset < ids.size(); offset += BATCH_SIZE) {
            var batch = ids.subList(offset, Math.min(offset + BATCH_SIZE, ids.size()));
            genres.findNamesByMovieIds(batch).forEach(genre -> {
                if (genre.name() != null && !genre.name().isBlank())
                    names.computeIfAbsent(genre.movieId(), ignored -> new ArrayList<>()).add(genre.name());
            });
        }
        return new MetadataSnapshot(rows.stream().map(row -> new MovieSnapshot(row.movieId(), row.title(),
                row.ageRating(), row.duration(), row.synopsis(), names.getOrDefault(row.movieId(), List.of())
                .stream().distinct().toList())).toList());
    }

    public record MovieSnapshot(Integer movieId, String title, String ageRating, short duration,
                                 String synopsis, List<String> genres) {
        public MovieSnapshot { genres = List.copyOf(genres); }
    }
    public record MetadataSnapshot(List<MovieSnapshot> movies) {
        public MetadataSnapshot { movies = List.copyOf(movies); }
    }
    public record ShowtimeSnapshot(List<ChatbotShowtimeData> rows) {
        public ShowtimeSnapshot { rows = List.copyOf(rows); }
    }
}
