package com.cinema.management.service.cache.movie;

import com.cinema.management.repository.movie.MovieGenreRepository;
import com.cinema.management.repository.movie.MovieRepository;
import com.cinema.management.repository.movie.ReviewRepository;
import com.cinema.management.repository.movie.projection.MovieCardData;
import com.cinema.management.repository.movie.projection.MovieRatingTotals;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.Cache;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.*;

@Service
public class MovieCatalogCache {
    private static final Logger log = LoggerFactory.getLogger(MovieCatalogCache.class);
    private static final String KEY = "all";
    // Stay comfortably below SQL Server's 2,100 parameter limit.
    private static final int BATCH_SIZE = 1000;
    private final MovieRepository movies;
    private final MovieGenreRepository genres;
    private final ReviewRepository reviews;
    private final Cache cache;

    public MovieCatalogCache(MovieRepository movies, MovieGenreRepository genres, ReviewRepository reviews,
                             @Qualifier("movieCatalogStore") Cache cache) {
        this.movies = movies;
        this.genres = genres;
        this.reviews = reviews;
        this.cache = cache;
    }

    @Transactional(readOnly = true)
    public List<MovieCardSnapshot> getCards() {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            return load();
        }
        return cachedCards();
    }

    // Coalesce cold reads in this instance. This is not a distributed lock.
    private synchronized List<MovieCardSnapshot> cachedCards() {
        try {
            CatalogSnapshot snapshot = cache.get(KEY, CatalogSnapshot.class);
            if (snapshot != null) return snapshot.cards();
        } catch (RuntimeException exception) {
            warn("read", exception);
            return load();
        }
        List<MovieCardSnapshot> cards = load();
        try {
            cache.put(KEY, new CatalogSnapshot(cards));
        } catch (RuntimeException exception) {
            warn("write", exception);
        }
        return cards;
    }

    public void evictAfterCommit() {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evict();
                }
            });
        } else {
            evict();
        }
    }

    private synchronized void evict() {
        try {
            cache.evict(KEY);
        } catch (RuntimeException exception) {
            // The DB has already committed. Log failure; TTL bounds stale data in Redis.
            warn("eviction after commit; stale entries may remain until TTL expires", exception);
        }
    }

    private void warn(String operation, RuntimeException exception) {
        log.warn("Movie catalog cache {} failed ({}); database remains authoritative",
                operation, exception.getClass().getSimpleName());
    }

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
