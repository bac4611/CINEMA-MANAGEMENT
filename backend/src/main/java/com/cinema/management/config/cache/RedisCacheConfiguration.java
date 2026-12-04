package com.cinema.management.config.cache;

import com.cinema.management.service.cache.movie.MovieCatalogCache.CatalogSnapshot;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.Cache;
import org.springframework.cache.support.NoOpCache;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
public class RedisCacheConfiguration {
    @Bean("movieCatalogStore")
    public Cache movieCatalogStore(RedisConnectionFactory connectionFactory, ObjectMapper json,
            @Value("${cinema.cache.catalog.enabled:true}") boolean enabled,
            @Value("${cinema.cache.catalog.ttl:3m}") Duration ttl,
            @Value("${cinema.cache.redis-prefix:cinema:local:v1:}") String prefix) {
        if (!enabled) return new NoOpCache("movie-catalog");
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("cinema.cache.catalog.ttl must be positive");
        }
        var serializer = new JacksonJsonRedisSerializer<>(json, CatalogSnapshot.class);
        var configuration = org.springframework.data.redis.cache.RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(ttl)
                .disableCachingNullValues()
                .prefixCacheNameWith(prefix)
                .serializeValuesWith(SerializationPair.fromSerializer(serializer));
        // Deliberately use explicit get/put/evict in MovieCatalogCache for DB fallback.
        // Wait for writes/evictions so afterCommit really invalidates before returning,
        // and Redis failures are observable by the database fallback/error handling.
        var writer = RedisCacheWriter.create(connectionFactory, options -> options.immediateWrites());
        return RedisCacheManager.builder(writer).cacheDefaults(configuration).build()
                .getCache("movie-catalog");
    }
}
