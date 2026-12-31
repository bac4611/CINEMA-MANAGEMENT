package com.cinema.management.service.cache.movie;

import com.cinema.management.repository.movie.MovieGenreRepository;
import com.cinema.management.repository.movie.MovieRepository;
import com.cinema.management.repository.movie.ReviewRepository;
import com.cinema.management.repository.movie.projection.MovieCardData;
import com.cinema.management.repository.movie.projection.MovieRatingTotals;
import com.cinema.management.service.cache.PublicReadCache;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.Cache;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

@Service
public class MovieCatalogCache {
    private static final String KEY = "all";
    // Stay comfortably below SQL Server's 2,100 parameter limit.
    private static final int BATCH_SIZE = 1000;
    private final MovieRepository movies;
    private final MovieGenreRepository genres;
    private final ReviewRepository reviews;
    private final PublicReadCache<CatalogSnapshot> cache;

    public MovieCatalogCache(MovieRepository movies, MovieGenreRepository genres, ReviewRepository reviews,
                             @Qualifier("movieCatalogStore") Cache cache) {
        this.movies = movies;
        this.genres = genres;
        this.reviews = reviews;
        this.cache = new PublicReadCache<>(cache, CatalogSnapshot.class);
    }

    @Transactional(readOnly = true)
    public List<MovieCardSnapshot> getCards() {
        return cache.get(KEY, () -> new CatalogSnapshot(load())).cards();
    }

    public void evictAfterCommit() { cache.evictAfterCommit(KEY); }

    private List<MovieCardSnapshot> load() {
        List<MovieCardData> cards = movies.findAllCardData();
        if (cards.isEmpty()) return List.of();
        List<Integer> ids = cards.stream().map(MovieCardData::movieId).toList();
        Map<Integer, List<String>> genresByMovie = new HashMap<>();
        Map<Integer, MovieRatingTotals> ratingsByMovie = new HashMap<>();
        for (int offset = 0; offset < ids.size(); offset += BATCH_SIZE) {
            List<Integer> batch = ids.subList(offset, Math.min(offset + BATCH_SIZE, ids.size()));
            genres.findNamesByMovieIds(batch).forEach(genre -> genresByMovie
                    .computeIfAbsent(genre.movieId(), ignored -> new ArrayList<>()).add(genre.name()));
            reviews.findRatingTotalsByMovieIds(batch, "Visible")
                    .forEach(rating -> ratingsByMovie.put(rating.movieId(), rating));
        }
        return cards.stream().map(card -> {
            MovieRatingTotals rating = ratingsByMovie.get(card.movieId());
            return new MovieCardSnapshot(card.movieId(), card.title(), card.duration(), card.posterUrl(),
                    card.synopsis(), card.releaseDate(), card.ageRating(), card.trailer(),
                    String.join(", ", genresByMovie.getOrDefault(card.movieId(), List.of())),
                    rating == null ? BigDecimal.ZERO : rating.totalRating(),
                    rating == null ? 0 : rating.ratingCount());
        }).toList();
    }

    /** Explicit root type preserves record, LocalDate and BigDecimal types in JSON. */
    public record CatalogSnapshot(List<MovieCardSnapshot> cards) {
        public CatalogSnapshot {
            cards = List.copyOf(cards);
        }
    }
}
