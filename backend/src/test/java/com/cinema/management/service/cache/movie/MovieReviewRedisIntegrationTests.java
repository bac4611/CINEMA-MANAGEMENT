package com.cinema.management.service.cache.movie;

import com.cinema.management.config.cache.RedisCacheConfiguration;
import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.movie.Movie;
import com.cinema.management.model.entity.movie.Review;
import com.cinema.management.model.viewmodel.home.MovieReviewFormViewModel;
import com.cinema.management.service.home.HomeService;
import com.cinema.management.util.Vietnam;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@EnabledIfEnvironmentVariable(named = "REDIS_TEST_PORT", matches = "\\d+")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:review_redis;MODE=MSSQLServer;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.naming.physical-strategy=org.hibernate.boot.model.naming.PhysicalNamingStrategyStandardImpl",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "cinema.cache.reviews.enabled=true", "cinema.cache.schedule.enabled=true",
        "cinema.cache.redis-prefix=cinema:review-test:v1:",
        "spring.data.redis.host=127.0.0.1", "spring.data.redis.port=${REDIS_TEST_PORT}",
        "spring.data.redis.password=", "spring.data.redis.timeout=2s"
})
class MovieReviewRedisIntegrationTests {
    @Autowired HomeService home;
    @Autowired MovieReviewCache reviews;
    @Autowired @Qualifier("movieReviewCacheManager") CacheManager manager;
    @Autowired EntityManager em;
    @Autowired EntityManagerFactory emf;
    @Autowired PlatformTransactionManager transactions;
    @Autowired RedisConnectionFactory redis;
    @Autowired StringRedisTemplate strings;
    @Autowired ObjectMapper json;
    @Autowired WebApplicationContext context;
    private TransactionTemplate write;
    private int movieId, userId, otherId;

    @BeforeEach
    void fixture() {
        write = new TransactionTemplate(transactions);
        write.executeWithoutResult(status -> {
            Movie movie = movie("Reviews " + UUID.randomUUID()); movieId = movie.getMovieId();
            otherId = movie("Other " + UUID.randomUUID()).getMovieId();
            User author = new User(); author.setFullName("Public reviewer"); author.setStatus(true);
            author.setEmail(UUID.randomUUID() + "@example.com"); author.setRole("KhachHang");
            em.persist(author); userId = author.getUserId();
            // Identical timestamps force the review ID tiebreaker to order pages deterministically.
            LocalDateTime at = LocalDateTime.now(Clock.systemUTC()).minusDays(1);
            Review parent = null;
            for (int i = 0; i < 23; i++) {
                Review review = review(movie, author, "Public " + i, "4.50", "Visible", at);
                if (i == 0) parent = review;
            }
            review(movie, author, "Hidden", "5.00", "Hidden", at);
            review(movie, author, "Deleted", "5.00", "Deleted", at);
            review(movie, author, "No rating", null, "Visible", at);
            Review reply = review(movie, author, "Reply", "5.00", "Visible", at);
            reply.setParentReview(parent);
        });
        store(movieId).clear(); store(otherId).clear();
    }

    @AfterEach
    void cleanup() { store(movieId).clear(); store(otherId).clear(); }

    @Test
    void pagesAreBoundedOrderedAndKeepGlobalSummaryWhileWarmReadsExecuteZeroSql() throws Exception {
        var stats = stats();
        var first = home.getMovieDetails(movieId).orElseThrow();
        assertEquals(6, stats.getPrepareStatementCount());
        assertEquals(23, first.getReviewCount()); assertEquals(10, first.getReviews().size());
        assertEquals(new BigDecimal("4.50"), first.getAverageRating());
        assertEquals("Public 22", first.getReviews().getFirst().getComment());
        assertEquals(3, first.getReviewTotalPages());
        first.getReviews().getFirst().setComment("Mutation must not leak");
        first.getReviewSummary().setTotalRatings(999);
        stats.clear();
        var warm = home.getMovieDetails(movieId).orElseThrow();
        assertEquals(0, stats.getPrepareStatementCount());
        assertEquals("Public 22", warm.getReviews().getFirst().getComment());
        assertEquals(23, warm.getReviewSummary().getTotalRatings());
        stats.clear();
        var second = home.getMovieDetails(movieId, 2).orElseThrow();
        assertEquals(1, stats.getPrepareStatementCount(), "Only the next bounded page is loaded");
        assertEquals(0, stats.getEntityLoadCount(), "Review queries must not hydrate account entities");
        assertEquals("Public 12", second.getReviews().getFirst().getComment());
        assertEquals(23, second.getReviewCount());
        assertTrue(Collections.disjoint(warm.getReviews().stream().map(r -> r.getReviewId()).toList(),
                second.getReviews().stream().map(r -> r.getReviewId()).toList()));
        assertEquals(3, home.getMovieDetails(movieId, Integer.MAX_VALUE).orElseThrow().getReviews().size());
        assertEquals(1, home.getMovieDetails(movieId, -1).orElseThrow().getReviewPage());
        var mvc = webAppContextSetup(context).apply(springSecurity()).build();
        for (String path : List.of("/movies/details/" + movieId, "/movies/details?id=" + movieId)) {
            stats.clear();
            String html = mvc.perform(get(path).param("reviewPage", "2")).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(0, stats.getPrepareStatementCount());
            assertTrue(html.contains("Public 12")); assertFalse(html.contains("Public 22"));
            assertTrue(html.contains("Trang 2 / 3")); assertTrue(html.contains("reviewPage=3#reviews"));
            assertFalse(html.contains("Hidden")); assertFalse(html.contains("Reply"));
        }
        String key = "cinema:review-test:v1:movie-reviews:" + movieId + "::page:10:1";
        Long ttl = strings.getExpire(key, TimeUnit.SECONDS);
        assertNotNull(ttl); assertTrue(ttl > 1800 && ttl <= 1860, "Kept 30 minutes longer for background refreshes");
        String payload = strings.opsForValue().get(key);
        assertNotNull(payload); assertFalse(payload.contains("@example.com"));
        assertFalse(payload.contains("userId")); assertFalse(payload.contains("password"));
    }

    @Test
    void newReviewInvalidatesEveryPageAndSummaryOnlyForItsMovieAfterCommit() {
        home.getMovieDetails(movieId, 1); home.getMovieDetails(movieId, 2); home.getMovieDetails(otherId);
        assertNotNull(store(movieId).get("page:10:2"));
        assertEquals(HomeService.ReviewStatus.SUCCESS, home.addReview(userId, form("New review", "5.00")).status());
        assertNull(store(movieId).get("summary")); assertNull(store(movieId).get("page:10:1"));
        assertNull(store(movieId).get("page:10:2")); assertNotNull(store(otherId).get("summary"));
        var fresh = home.getMovieDetails(movieId).orElseThrow();
        assertEquals(24, fresh.getReviewCount()); assertEquals(new BigDecimal("4.52"), fresh.getAverageRating());
        assertEquals("New review", fresh.getReviews().getFirst().getComment());
    }

    @Test
    void rollbackAndInvalidReviewPreserveCacheAndUncommittedReviewsStayPrivate() {
        home.getMovieDetails(movieId);
        write.executeWithoutResult(status -> {
            assertEquals(HomeService.ReviewStatus.SUCCESS, home.addReview(userId, form("Rolled back", "5")).status());
            assertNotNull(store(movieId).get("summary"));
            assertEquals(24, home.getMovieDetails(movieId).orElseThrow().getReviewCount());
            assertEquals(23, store(movieId).get("summary", MovieReviewCache.ReviewSnapshot.class).ratingCount());
            status.setRollbackOnly();
        });
        var stats = stats();
        assertEquals(23, home.getMovieDetails(movieId).orElseThrow().getReviewCount());
        assertEquals(0, stats.getPrepareStatementCount());
        assertEquals(HomeService.ReviewStatus.INVALID, home.addReview(userId, form("", "5")).status());
        assertNotNull(store(movieId).get("page:10:1"));
    }

    @Test
    void warmPublicReviewsDoNotCacheAccountStatusOrCsrfAndMissingMoviesStopEarly() throws Exception {
        home.getMovieDetails(movieId);
        var mvc = webAppContextSetup(context).apply(springSecurity()).build();
        var stats = stats();
        String html = mvc.perform(get("/movies/details/" + movieId)
                        .with(user("viewer").roles("KhachHang")).sessionAttr("UserID", userId))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("data-review-form")); assertTrue(html.contains("name=\"_csrf\""));
        assertEquals(1, stats.getPrepareStatementCount());
        write.executeWithoutResult(status -> em.find(User.class, userId).setStatus(false));
        stats.clear();
        html = mvc.perform(get("/movies/details/" + movieId).with(user("viewer").roles("KhachHang"))
                        .sessionAttr("UserID", userId)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertFalse(html.contains("data-review-form")); assertEquals(1, stats.getPrepareStatementCount());
        stats.clear(); assertTrue(home.getMovieDetails(Integer.MAX_VALUE).isEmpty());
        assertEquals(1, stats.getPrepareStatementCount());
    }

    @Test
    void emptyListsAndZeroRatingsAreSupportedAndRedisReallyExpiresEntries() throws Exception {
        assertTrue(reviews.getReviews(otherId, 1).reviews().isEmpty());
        var stats = stats(); assertEquals(0, reviews.getReviews(otherId, 1).totalRatings());
        assertEquals(0, stats.getPrepareStatementCount());
        write.executeWithoutResult(status -> {
            review(em.getReference(Movie.class, otherId), em.getReference(User.class, userId), "Zero", "0.00",
                    "Visible", LocalDateTime.now(Clock.systemUTC()));
            reviews.evictAfterCommit(otherId);
        });
        assertEquals(1, reviews.getReviews(otherId, 1).totalRatings());
        assertEquals(new BigDecimal("0.00"), reviews.getReviews(otherId, 1).averageRating());
        var shortManager = new RedisCacheConfiguration(new com.cinema.management.service.cache.CacheRefresher(transactions, Duration.ZERO)).movieReviewCacheManager(redis, json, true,
                Duration.ofSeconds(1), "cinema:review-expiry:v1:");
        var expiring = shortManager.getCache("movie-reviews:" + movieId);
        expiring.put("summary", new MovieReviewCache.ReviewSnapshot(List.of(), BigDecimal.ZERO, 0));
        assertNotNull(expiring.get("summary"));
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (expiring.get("summary") != null && System.nanoTime() < deadline) Thread.sleep(25);
        assertNull(expiring.get("summary"));
    }

    private Cache store(int id) { return manager.getCache("movie-reviews:" + id); }
    private Statistics stats() { var stats = emf.unwrap(SessionFactory.class).getStatistics(); stats.clear(); return stats; }
    private Movie movie(String name) {
        Movie movie = new Movie(); movie.setTitle(name); movie.setDuration((short) 100);
        movie.setReleaseDate(Vietnam.today()); movie.setPosterUrl("/poster.jpg");
        movie.setTrailer("https://youtu.be/test"); em.persist(movie); return movie;
    }
    private Review review(Movie movie, User user, String content, String rating, String status, LocalDateTime at) {
        Review review = new Review(); review.setMovie(movie); review.setUser(user); review.setContent(content);
        review.setRating(rating == null ? null : new BigDecimal(rating)); review.setStatus(status);
        review.setCreatedAt(at); em.persist(review); return review;
    }
    private MovieReviewFormViewModel form(String content, String rating) {
        var form = new MovieReviewFormViewModel(); form.setMovieId(movieId);
        form.setComment(content); form.setRating(new BigDecimal(rating)); return form;
    }
}
