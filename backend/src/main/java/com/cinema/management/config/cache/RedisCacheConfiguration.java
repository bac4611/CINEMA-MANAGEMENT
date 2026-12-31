package com.cinema.management.config.cache;

import com.cinema.management.service.cache.CacheRefresher;
import com.cinema.management.service.cache.RefreshingStore;
import com.cinema.management.service.cache.movie.MovieCatalogCache.CatalogSnapshot;
import com.cinema.management.service.cache.movie.MovieReviewCache.ReviewSnapshot;
import com.cinema.management.service.cache.chatbot.ChatbotDataCache.MetadataSnapshot;
import com.cinema.management.service.cache.chatbot.ChatbotDataCache.ShowtimeSnapshot;
import com.cinema.management.service.cache.theater.SeatLayoutCache.LayoutSnapshot;
import com.cinema.management.service.cache.theater.ShowtimeCache.BookingSnapshot;
import com.cinema.management.service.cache.theater.ShowtimeCache.DetailsSnapshot;
import com.cinema.management.service.cache.theater.ShowtimeCache.MovieSnapshot;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.support.NoOpCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.cache.BatchStrategies;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;

@Configuration(proxyBeanMethods = false)
public class RedisCacheConfiguration {
    private final CacheRefresher refresher;

    public RedisCacheConfiguration(CacheRefresher refresher) {
        this.refresher = refresher;
    }

    @Bean("movieCatalogStore")
    public Cache movieCatalogStore(RedisConnectionFactory connectionFactory, ObjectMapper json,
            @Value("${cinema.cache.catalog.enabled:true}") boolean enabled,
            @Value("${cinema.cache.catalog.ttl:3m}") Duration ttl,
            @Value("${cinema.cache.redis-prefix:cinema:local:v1:}") String prefix) {
        return createStore(connectionFactory, json, enabled, ttl, prefix, "movie-catalog", CatalogSnapshot.class);
    }

    @Bean("seatLayoutStore")
    public Cache seatLayoutStore(RedisConnectionFactory connectionFactory, ObjectMapper json,
            @Value("${cinema.cache.seat-layout.enabled:true}") boolean enabled,
            @Value("${cinema.cache.seat-layout.ttl:15m}") Duration ttl,
            @Value("${cinema.cache.redis-prefix:cinema:local:v1:}") String prefix) {
        return createStore(connectionFactory, json, enabled, ttl, prefix, "seat-layout", LayoutSnapshot.class);
    }

    @Bean("bookingScheduleStore")
    public Cache bookingScheduleStore(RedisConnectionFactory connectionFactory, ObjectMapper json,
            @Value("${cinema.cache.schedule.enabled:true}") boolean enabled,
            @Value("${cinema.cache.schedule.ttl:60s}") Duration ttl,
            @Value("${cinema.cache.redis-prefix:cinema:local:v1:}") String prefix) {
        return createStore(connectionFactory, json, enabled, ttl, prefix, "booking-schedule", BookingSnapshot.class);
    }

    @Bean("bookingDetailsStore")
    public Cache bookingDetailsStore(RedisConnectionFactory connectionFactory, ObjectMapper json,
            @Value("${cinema.cache.schedule.enabled:true}") boolean enabled,
            @Value("${cinema.cache.schedule.ttl:60s}") Duration ttl,
            @Value("${cinema.cache.redis-prefix:cinema:local:v1:}") String prefix) {
        return createStore(connectionFactory, json, enabled, ttl, prefix, "booking-details", DetailsSnapshot.class);
    }

    @Bean("movieScheduleStore")
    public Cache movieScheduleStore(RedisConnectionFactory connectionFactory, ObjectMapper json,
            @Value("${cinema.cache.schedule.enabled:true}") boolean enabled,
            @Value("${cinema.cache.schedule.ttl:60s}") Duration ttl,
            @Value("${cinema.cache.redis-prefix:cinema:local:v1:}") String prefix) {
        return createStore(connectionFactory, json, enabled, ttl, prefix, "movie-schedule", MovieSnapshot.class);
    }

    @Bean("movieReviewCacheManager")
    public CacheManager movieReviewCacheManager(RedisConnectionFactory connectionFactory, ObjectMapper json,
            @Value("${cinema.cache.reviews.enabled:true}") boolean enabled,
            @Value("${cinema.cache.reviews.ttl:60s}") Duration ttl,
            @Value("${cinema.cache.redis-prefix:cinema:local:v1:}") String prefix) {
        return createManager(connectionFactory, json, enabled, ttl, prefix, "movie-reviews", ReviewSnapshot.class);
    }

    @Bean("chatbotMoviesStore")
    public Cache chatbotMoviesStore(RedisConnectionFactory connectionFactory, ObjectMapper json,
            @Value("${cinema.cache.chatbot.enabled:true}") boolean enabled,
            @Value("${cinema.cache.chatbot.movies-ttl:5m}") Duration ttl,
            @Value("${cinema.cache.redis-prefix:cinema:local:v1:}") String prefix) {
        return createStore(connectionFactory, json, enabled, ttl, prefix, "chatbot-movies", MetadataSnapshot.class);
    }

    @Bean("chatbotShowtimesStore")
    public Cache chatbotShowtimesStore(RedisConnectionFactory connectionFactory, ObjectMapper json,
            @Value("${cinema.cache.chatbot.enabled:true}") boolean enabled,
            @Value("${cinema.cache.chatbot.showtimes-ttl:60s}") Duration ttl,
            @Value("${cinema.cache.redis-prefix:cinema:local:v1:}") String prefix) {
        return createStore(connectionFactory, json, enabled, ttl, prefix, "chatbot-showtimes", ShowtimeSnapshot.class);
    }

    private <T> Cache createStore(RedisConnectionFactory connectionFactory, ObjectMapper json, boolean enabled,
                                  Duration ttl, String prefix, String name, Class<T> type) {
        return createManager(connectionFactory, json, enabled, ttl, prefix, name, type).getCache(name);
    }

    private <T> CacheManager createManager(RedisConnectionFactory connectionFactory, ObjectMapper json, boolean enabled,
                                  Duration ttl, String prefix, String name, Class<T> type) {
        if (!enabled) return new NoOpCacheManager();
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException(name + " cache TTL must be positive");
        }
        var serializer = new JacksonJsonRedisSerializer<>(json, type);
        var configuration = org.springframework.data.redis.cache.RedisCacheConfiguration.defaultCacheConfig()
                // Kept longer than its lifetime: shown while a newer value is loaded in the background.
                .entryTtl(ttl.plus(refresher.staleFor()))
                .disableCachingNullValues()
                .prefixCacheNameWith(prefix)
                .serializeValuesWith(SerializationPair.fromSerializer(serializer));
        // Deliberately use explicit get/put/evict in MovieCatalogCache for DB fallback.
        // Wait for writes/evictions so afterCommit really invalidates before returning,
        // and Redis failures are observable by the database fallback/error handling.
        var writer = RedisCacheWriter.create(connectionFactory, options -> options.immediateWrites()
                .batchStrategy(BatchStrategies.scan(1000)));
        var redis = RedisCacheManager.builder(writer).cacheDefaults(configuration).build();
        var stores = new ConcurrentHashMap<String, Cache>();
        return new CacheManager() {
            @Override public Cache getCache(String cache) {
                return stores.computeIfAbsent(cache, id -> new RefreshingStore(redis.getCache(id), ttl, refresher));
            }
            @Override public Collection<String> getCacheNames() { return redis.getCacheNames(); }
        };
    }
}
