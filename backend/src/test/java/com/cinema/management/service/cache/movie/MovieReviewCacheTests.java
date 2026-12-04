package com.cinema.management.service.cache.movie;

import com.cinema.management.repository.movie.ReviewRepository;
import com.cinema.management.repository.movie.projection.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MovieReviewCacheTests {
    private final ReviewRepository reviews = mock(ReviewRepository.class);
    private final ConcurrentMapCacheManager stores = new ConcurrentMapCacheManager();
    private final MovieReviewCache cache = new MovieReviewCache(reviews, stores);

    @AfterEach
    void cleanup() {
        if (TransactionSynchronizationManager.isSynchronizationActive())
            TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.clear();
    }

    @Test
    void pagesShareMovieSummaryAndKeepGlobalRatingAndBoundedKeys() {
        when(reviews.findRatingTotalsByMovieIds(List.of(1), "Visible"))
                .thenReturn(List.of(new MovieRatingTotals(1, new BigDecimal("103.50"), 23L)));
        when(reviews.findPublicReviewPage(1, PageRequest.of(0, 10))).thenReturn(List.of(row(10)));
        when(reviews.findPublicReviewPage(1, PageRequest.of(1, 10))).thenReturn(List.of(row(20)));
        assertEquals(10, cache.getReviews(1, 1).reviews().getFirst().reviewId());
        var second = cache.getReviews(1, 2);
        assertEquals(20, second.reviews().getFirst().reviewId());
        assertEquals(23, second.totalRatings());
        assertEquals(new BigDecimal("4.50"), second.averageRating());
        assertEquals(3, second.totalPages());
        assertEquals(1, cache.getReviews(1, Integer.MIN_VALUE).page());
        assertEquals(3, cache.getReviews(1, Integer.MAX_VALUE).page());
        cache.getReviews(1, 2);
        verify(reviews).findRatingTotalsByMovieIds(List.of(1), "Visible");
        verify(reviews).findPublicReviewPage(1, PageRequest.of(0, 10));
        verify(reviews).findPublicReviewPage(1, PageRequest.of(1, 10));
        verify(reviews).findPublicReviewPage(1, PageRequest.of(2, 10));
        verifyNoMoreInteractions(reviews);
        assertNull(stores.getCache("movie-reviews:1").get("page:10:" + Integer.MAX_VALUE));
        assertThrows(UnsupportedOperationException.class, () -> second.reviews().clear());
    }

    @Test
    void emptyMovieReviewsAreCachedWithoutIssuingPageQuery() {
        var empty = cache.getReviews(1, 999);
        assertEquals(1, empty.page()); assertEquals(1, empty.totalPages());
        assertEquals(0, empty.totalRatings()); assertEquals(BigDecimal.ZERO, empty.averageRating());
        assertTrue(empty.reviews().isEmpty());
        cache.getReviews(1, 1);
        verify(reviews).findRatingTotalsByMovieIds(List.of(1), "Visible");
        verifyNoMoreInteractions(reviews);
    }

    @Test
    void invalidationWaitsForCommitAndClearsEveryPageOnlyForTheAffectedMovie() {
        cache.getReviews(1, 1); cache.getReviews(2, 1);
        stores.getCache("movie-reviews:1").put("page:10:99", "stale page");
        beginWrite(); cache.evictAfterCommit(1);
        assertNotNull(stores.getCache("movie-reviews:1").get("summary"));
        cleanup(); // rollback: callbacks must not run
        assertNotNull(stores.getCache("movie-reviews:1").get("summary"));
        beginWrite(); cache.evictAfterCommit(1);
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertNull(stores.getCache("movie-reviews:1").get("summary"));
        assertNull(stores.getCache("movie-reviews:1").get("page:10:99"));
        assertNotNull(stores.getCache("movie-reviews:2").get("summary"));
    }

    @Test
    void writeTransactionBypassesOldSummaryWithoutPublishingUncommittedReviewData() {
        cache.getReviews(1, 1);
        beginWrite();
        when(reviews.findRatingTotalsByMovieIds(List.of(1), "Visible"))
                .thenReturn(List.of(new MovieRatingTotals(1, BigDecimal.ONE, 1L)));
        when(reviews.findPublicReviewPage(1, PageRequest.of(0, 10))).thenReturn(List.of(row(1)));
        assertEquals(1, cache.getReviews(1, 1).totalRatings());
        cleanup();
        assertEquals(0, cache.getReviews(1, 1).totalRatings());
    }

    @Test
    void redisFailureFallsBackAndDoesNotPreventCommittedInvalidation() {
        Cache broken = mock(Cache.class); CacheManager manager = mock(CacheManager.class);
        when(manager.getCache(anyString())).thenReturn(broken);
        when(broken.get(any(), any(Class.class))).thenThrow(new DataAccessResourceFailureException("offline"));
        doThrow(new DataAccessResourceFailureException("offline")).when(broken).clear();
        when(reviews.findRatingTotalsByMovieIds(List.of(1), "Visible"))
                .thenReturn(List.of(new MovieRatingTotals(1, BigDecimal.ONE, 1L)));
        when(reviews.findPublicReviewPage(1, PageRequest.of(0, 10))).thenReturn(List.of(row(1)));
        var fallback = new MovieReviewCache(reviews, manager);
        assertEquals(1, fallback.getReviews(1, 1).reviews().size());
        assertDoesNotThrow(() -> fallback.evictAfterCommit(1));
    }

    private void beginWrite() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
    }
    private PublicReviewData row(int id) {
        return new PublicReviewData(id, new BigDecimal("4.50"), "Comment", LocalDateTime.of(2026, 12, 5, 10, 0), "Reviewer");
    }
}
