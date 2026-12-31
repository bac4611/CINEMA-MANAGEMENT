package com.cinema.management.service.cache.movie;

import com.cinema.management.repository.movie.*;
import com.cinema.management.repository.movie.projection.MovieCardData;
import com.cinema.management.service.cache.movie.MovieCatalogCache.CatalogSnapshot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.concurrent.ConcurrentMapCache;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MovieCatalogCacheTests {
    private final MovieRepository movies = mock(MovieRepository.class);
    private final MovieGenreRepository genres = mock(MovieGenreRepository.class);
    private final ReviewRepository reviews = mock(ReviewRepository.class);
    private final Cache store = new ConcurrentMapCache("movie-catalog");
    private final MovieCatalogCache catalog = new MovieCatalogCache(movies, genres, reviews, store);

    @AfterEach
    void clearTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.clear();
    }

    @Test
    void warmReadAvoidsAllThreeQueriesAndEmptyCatalogIsCached() {
        when(movies.findAllCardData()).thenReturn(List.of(card("Original")));
        var cold = catalog.getCards();
        var warm = catalog.getCards();
        assertEquals(cold, warm);
        verify(movies).findAllCardData();
        verify(genres).findNamesByMovieIds(List.of(1));
        verify(reviews).findRatingTotalsByMovieIds(List.of(1), "Visible");
        verifyNoMoreInteractions(movies, genres, reviews);
        assertThrows(UnsupportedOperationException.class, () -> warm.clear());

        catalog.evictAfterCommit();
        when(movies.findAllCardData()).thenReturn(List.of());
        assertTrue(catalog.getCards().isEmpty());
        assertTrue(catalog.getCards().isEmpty());
        verify(movies, times(2)).findAllCardData();
    }

    @Test
    void evictionWaitsForCommitAndRollbackKeepsOldCache() {
        when(movies.findAllCardData()).thenReturn(List.of(card("Original")));
        catalog.getCards();
        beginWrite();
        catalog.evictAfterCommit();
        assertNotNull(store.get("all"));
        TransactionSynchronizationManager.getSynchronizations().forEach(
                sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        assertNotNull(store.get("all"));
        clearTransaction();

        beginWrite();
        catalog.evictAfterCommit();
        assertNotNull(store.get("all"));
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertNull(store.get("all"));
    }

    @Test
    void writeTransactionBypassesSharedCacheWithoutPublishingUncommittedValues() {
        when(movies.findAllCardData()).thenReturn(List.of(card("Committed")));
        catalog.getCards();
        beginWrite();
        when(movies.findAllCardData()).thenReturn(List.of(card("Uncommitted")));
        assertEquals("Uncommitted", catalog.getCards().getFirst().title());
        assertEquals("Committed", store.get("all", CatalogSnapshot.class).cards().getFirst().title());
        clearTransaction();
        assertEquals("Committed", catalog.getCards().getFirst().title());
    }

    @Test
    void redisReadFailureFallsBackWithoutAttemptingAnotherRedisWrite() {
        Cache broken = mock(Cache.class);
        when(broken.get("all", CatalogSnapshot.class)).thenThrow(
                new DataAccessResourceFailureException("offline"));
        when(movies.findAllCardData()).thenReturn(List.of(card("Available")));
        var fallback = new MovieCatalogCache(movies, genres, reviews, broken);
        assertEquals("Available", fallback.getCards().getFirst().title());
        verify(broken).get("all", CatalogSnapshot.class);
        verify(broken, never()).put(any(), any());
    }

    @Test
    void redisWriteAndEvictionFailuresDoNotFailSuccessfulDatabaseOperations() {
        Cache broken = mock(Cache.class);
        doThrow(new DataAccessResourceFailureException("offline")).when(broken).put(any(), any());
        doThrow(new DataAccessResourceFailureException("offline")).when(broken).evict("all");
        when(movies.findAllCardData()).thenReturn(List.of(card("Available")));
        var fallback = new MovieCatalogCache(movies, genres, reviews, broken);
        assertEquals("Available", fallback.getCards().getFirst().title());
        assertDoesNotThrow(fallback::evictAfterCommit);
    }

    private void beginWrite() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(false);
        TransactionSynchronizationManager.initSynchronization();
    }

    private MovieCardData card(String title) {
        return new MovieCardData(1, title, (short) 120, "/poster.jpg", "Synopsis",
                LocalDate.of(2026, 12, 5), "P", "trailer");
    }
}
