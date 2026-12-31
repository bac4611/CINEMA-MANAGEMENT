package com.cinema.management.service.cache.movie;

import com.cinema.management.config.cache.RedisCacheConfiguration;
import com.cinema.management.model.dto.request.StaffMovieRequest;
import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.movie.Movie;
import com.cinema.management.model.viewmodel.home.MovieReviewFormViewModel;
import com.cinema.management.model.viewmodel.home.MovieViewModel;
import com.cinema.management.service.home.HomeService;
import com.cinema.management.service.staff.StaffService;
import com.cinema.management.util.Vietnam;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

/** Runs against an isolated Redis port locally and the Redis service in CI. */
@EnabledIfEnvironmentVariable(named = "REDIS_TEST_PORT", matches = "\\d+")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:catalog_redis;MODE=MSSQLServer;DB_CLOSE_DELAY=-1",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "spring.jpa.hibernate.naming.physical-strategy=org.hibernate.boot.model.naming.PhysicalNamingStrategyStandardImpl",
        "cinema.cache.catalog.enabled=true",
        "cinema.cache.redis-prefix=cinema:integration-test:v1:",
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=${REDIS_TEST_PORT}",
        "spring.data.redis.password=",
        "spring.data.redis.timeout=2s"
})
class MovieCatalogRedisIntegrationTests {
    @Autowired HomeService home;
    @Autowired StaffService staff;
    @Autowired MovieCatalogCache catalog;
    @Autowired @Qualifier("movieCatalogStore") Cache store;
    @Autowired EntityManager em;
    @Autowired EntityManagerFactory emf;
    @Autowired PlatformTransactionManager transactions;
    @Autowired RedisConnectionFactory redis;
    @Autowired StringRedisTemplate strings;
    @Autowired ObjectMapper json;
    @Autowired WebApplicationContext context;
    private TransactionTemplate write;
    private int movieId;
    private String title;

    @BeforeEach
    void fixture() {
        store.evict("all"); // Fail the test if real Redis is unavailable.
        write = new TransactionTemplate(transactions);
        title = "Catalog " + UUID.randomUUID();
        movieId = write.execute(status -> {
            Movie movie = new Movie();
            movie.setTitle(title); movie.setDuration((short) 100);
            movie.setReleaseDate(Vietnam.today()); movie.setPosterUrl("/poster.jpg");
            movie.setTrailer("https://youtu.be/test");
            em.persist(movie);
            return movie.getMovieId();
        });
    }

    @AfterEach
    void evictTestKey() {
        store.evict("all");
    }

    @Test
    void realHomeAndMoviesPagesReuseJsonCacheWithoutAnySqlOrSharedViewModels() throws Exception {
        Statistics stats = stats();
        var first = current();
        assertEquals(3, stats.getPrepareStatementCount());
        first.setTitle("Must not leak");
        stats.clear();
        assertEquals(title, current().getTitle());
        assertEquals(0, stats.getPrepareStatementCount());
        var mvc = webAppContextSetup(context).apply(springSecurity()).build();
        for (String path : new String[]{"/home", "/movies"}) {
            stats.clear();
            String html = mvc.perform(get(path)).andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(html.contains(title));
            assertEquals(0, stats.getPrepareStatementCount(), path + " should use Redis");
        }
        Long ttl = strings.getExpire("cinema:integration-test:v1:movie-catalog::all", TimeUnit.SECONDS);
        assertNotNull(ttl);
        assertTrue(ttl > 1800 && ttl <= 1980, "Kept 30 minutes longer for background refreshes");
    }

    @Test
    void movieUpdateInvalidatesOnlyAfterCommitAndRollbackPreservesCachedValues() {
        current();
        write.executeWithoutResult(status -> {
            var form = form(title + " rollback"); form.setMovieId(movieId);
            assertEquals(StaffService.Status.SUCCESS, staff.updateMovie(form).status());
            assertEquals(form.getTitle(), current().getTitle());
            assertEquals(title, store.get("all", MovieCatalogCache.CatalogSnapshot.class).cards().stream()
                    .filter(card -> card.movieId() == movieId).findFirst().orElseThrow().title());
            status.setRollbackOnly();
        });
        Statistics stats = stats();
        assertEquals(title, current().getTitle());
        assertEquals(0, stats.getPrepareStatementCount());
        var form = form(title + " committed"); form.setMovieId(movieId);
        assertEquals(StaffService.Status.SUCCESS, staff.updateMovie(form).status());
        assertNull(store.get("all"));
        stats.clear();
        assertEquals(form.getTitle(), current().getTitle());
        assertEquals(3, stats.getPrepareStatementCount());
    }

    @Test
    void newReviewInvalidatesCachedRatingAfterCommit() {
        current();
        int userId = write.execute(status -> {
            User user = new User(); user.setFullName("Reviewer"); user.setStatus(true);
            user.setEmail(UUID.randomUUID() + "@example.com"); em.persist(user);
            return user.getUserId();
        });
        var form = new MovieReviewFormViewModel(); form.setMovieId(movieId);
        form.setComment("Hay"); form.setRating(new BigDecimal("4.50"));
        assertEquals(HomeService.ReviewStatus.SUCCESS, home.addReview(userId, form).status());
        assertNull(store.get("all"));
        assertEquals(new BigDecimal("4.50"), current().getAverageRating());
        assertEquals(1, current().getReviewCount());
    }

    @Test
    void creatingAndDeletingMoviesInvalidatesCatalog() {
        current();
        String added = "Added " + UUID.randomUUID();
        assertEquals(StaffService.Status.SUCCESS, staff.createMovie(form(added)).status());
        assertNull(store.get("all"));
        int addedId = home.getHomeMovies().stream().filter(movie -> movie.getTitle().equals(added))
                .findFirst().orElseThrow().getMovieId();
        assertEquals(StaffService.Status.SUCCESS, staff.deleteMovie(addedId).status());
        assertNull(store.get("all"));
        assertTrue(home.getHomeMovies().stream().noneMatch(movie -> movie.getMovieId() == addedId));
    }

    @Test
    void redisExpiresEntriesAndCorruptPayloadFallsBackToDatabase() throws Exception {
        var expiring = new RedisCacheConfiguration(new com.cinema.management.service.cache.CacheRefresher(transactions, Duration.ZERO)).movieCatalogStore(redis, json, true,
                Duration.ofSeconds(1), "cinema:integration-expiry:v1:");
        expiring.put("all", new MovieCatalogCache.CatalogSnapshot(catalog.getCards()));
        assertNotNull(expiring.get("all"));
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (expiring.get("all") != null && System.nanoTime() < deadline) Thread.sleep(25);
        assertNull(expiring.get("all"));
        strings.opsForValue().set("cinema:integration-test:v1:movie-catalog::all", "invalid-json",
                Duration.ofSeconds(10));
        Statistics stats = stats();
        assertEquals(title, current().getTitle());
        assertEquals(3, stats.getPrepareStatementCount());
    }

    private MovieViewModel current() {
        return home.getHomeMovies().stream().filter(movie -> movie.getMovieId() == movieId)
                .findFirst().orElseThrow();
    }

    private Statistics stats() {
        var stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear(); return stats;
    }

    private StaffMovieRequest form(String name) {
        var form = new StaffMovieRequest(); form.setTitle(name); form.setDuration((short) 100);
        form.setReleaseDate(Vietnam.today()); return form;
    }
}
