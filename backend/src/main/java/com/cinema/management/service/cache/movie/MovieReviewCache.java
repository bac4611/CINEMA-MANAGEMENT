package com.cinema.management.service.cache.movie;

import com.cinema.management.repository.movie.ReviewRepository;
import com.cinema.management.repository.movie.projection.PublicReviewData;
import com.cinema.management.service.cache.PublicReadCache;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.CacheManager;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Service
public class MovieReviewCache {
    public static final int PAGE_SIZE = 10;
    private final ReviewRepository reviews;
    private final CacheManager stores;
    // Created only after HomeService has found an existing movie.
    private final ConcurrentMap<Integer, PublicReadCache<ReviewSnapshot>> caches = new ConcurrentHashMap<>();

    public MovieReviewCache(ReviewRepository reviews, @Qualifier("movieReviewCacheManager") CacheManager stores) {
        this.reviews = reviews;
        this.stores = stores;
    }

    @Transactional(readOnly = true)
    public ReviewPage getReviews(int movieId, int requestedPage) {
        var cache = cache(movieId);
        ReviewSnapshot summary = cache.get("summary", () -> loadSummary(movieId));
        int total = Math.toIntExact(summary.ratingCount());
        int totalPages = total == 0 ? 1 : (total - 1) / PAGE_SIZE + 1;
        int page = Math.max(1, Math.min(requestedPage, totalPages));
        List<PublicReviewData> rows = total == 0 ? List.of() : cache.get("page:" + PAGE_SIZE + ":" + page,
                () -> new ReviewSnapshot(reviews.findPublicReviewPage(movieId, PageRequest.of(page - 1, PAGE_SIZE)),
                        summary.totalRating(), summary.ratingCount())).reviews();
        BigDecimal average = total == 0 ? BigDecimal.ZERO : summary.totalRating()
                .divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
        return new ReviewPage(rows, average, total, page, totalPages);
    }

    public void evictAfterCommit(int movieId) {
        // A separate cache namespace per movie clears summary + every page without
        // evicting other movies or enumerating potentially stale page counts.
        cache(movieId).clearAfterCommit();
    }

    private PublicReadCache<ReviewSnapshot> cache(int movieId) {
        return caches.computeIfAbsent(movieId, id -> new PublicReadCache<>(
                stores.getCache("movie-reviews:" + id), ReviewSnapshot.class));
    }

    private ReviewSnapshot loadSummary(int movieId) {
        return reviews.findRatingTotalsByMovieIds(List.of(movieId), "Visible").stream().findFirst()
                .map(total -> new ReviewSnapshot(List.of(), total.totalRating(), total.ratingCount()))
                .orElseGet(() -> new ReviewSnapshot(List.of(), BigDecimal.ZERO, 0));
    }

    public record ReviewSnapshot(List<PublicReviewData> reviews, BigDecimal totalRating, long ratingCount) {
        public ReviewSnapshot { reviews = List.copyOf(reviews); }
    }
    public record ReviewPage(List<PublicReviewData> reviews, BigDecimal averageRating, int totalRatings,
                              int page, int totalPages) { }
}
