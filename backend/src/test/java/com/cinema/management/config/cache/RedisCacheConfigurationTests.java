package com.cinema.management.config.cache;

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
        RedisCache cache = (RedisCache) new RedisCacheConfiguration().movieCatalogStore(
                mock(RedisConnectionFactory.class), new ObjectMapper(), true,
                Duration.ofMinutes(3), "cinema:test:v1:");
        var config = cache.getCacheConfiguration();
        assertEquals("cinema:test:v1:movie-catalog::", config.getKeyPrefixFor("movie-catalog"));
        assertEquals(Duration.ofMinutes(3), config.getTtlFunction().getTimeToLive("all", "value"));
        assertFalse(config.getAllowCacheNullValues());
    }
}
