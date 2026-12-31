package com.cinema.management.config.cache;

import com.cinema.management.service.cache.CacheRefresher;
import com.cinema.management.service.cache.RefreshingStore;
import org.springframework.cache.Cache;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import com.cinema.management.service.cache.movie.MovieCardSnapshot;
import com.cinema.management.service.cache.movie.MovieCatalogCache.CatalogSnapshot;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.cache.RedisCache;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class RedisCacheConfigurationTests {
    @Test
    void jsonRoundTripPreservesRecordDatesRatingsAndEmptyCatalog() {
        var serializer = new JacksonJsonRedisSerializer<>(new ObjectMapper(), CatalogSnapshot.class);
        var original = new CatalogSnapshot(List.of(new MovieCardSnapshot(1, "Phim Việt", (short) 100,
                "/poster.jpg", null, LocalDate.of(2026, 12, 5), "P", "trailer", "Drama",
                new BigDecimal("8.50"), 2)));
        assertEquals(original, serializer.deserialize(serializer.serialize(original)));
        var empty = new CatalogSnapshot(List.of());
        assertEquals(empty, serializer.deserialize(serializer.serialize(empty)));
    }

    @Test
    void redisStoreUsesVersionedPrefixAndConfiguredTtl() {
        var refresher = new CacheRefresher(mock(PlatformTransactionManager.class), Duration.ofMinutes(30));
        var store = new RedisCacheConfiguration(refresher).movieCatalogStore(
                mock(RedisConnectionFactory.class), new ObjectMapper(), true,
                Duration.ofMinutes(3), "cinema:test:v1:");
        assertInstanceOf(RefreshingStore.class, store);
        var managed = new RedisCacheConfiguration(refresher).movieReviewCacheManager(
                mock(RedisConnectionFactory.class), new ObjectMapper(), true,
                Duration.ofMinutes(1), "cinema:test:v1:");
        assertSame(managed.getCache("movie-reviews:1"), managed.getCache("movie-reviews:1"));
        var config = redis(store).getCacheConfiguration();
        assertEquals("cinema:test:v1:movie-catalog::", config.getKeyPrefixFor("movie-catalog"));
        assertEquals(Duration.ofMinutes(33), config.getTtlFunction().getTimeToLive("all", "value"));
        assertFalse(config.getAllowCacheNullValues());
    }

    private RedisCache redis(Cache store) {
        return (RedisCache) ReflectionTestUtils.getField(store, "store");
    }
}
