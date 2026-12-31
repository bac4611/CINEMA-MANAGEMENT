package com.cinema.management.service.cache;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import org.springframework.cache.Cache;

import java.time.Duration;
import java.util.concurrent.Callable;

/**
 * A store that keeps values past their lifetime and knows which ones are due for a refresh. The due times are kept
 * in memory, so everything found in Redis after a restart is refreshed on first use.
 */
public final class RefreshingStore implements Cache {
    private final Cache store;
    private final CacheRefresher refresher;
    private final com.github.benmanes.caffeine.cache.Cache<Object, Boolean> fresh;

    public RefreshingStore(Cache store, Duration lifetime, CacheRefresher refresher) {
        this(store, lifetime, refresher, Ticker.systemTicker());
    }

    RefreshingStore(Cache store, Duration lifetime, CacheRefresher refresher, Ticker ticker) {
        this.store = store;
        this.refresher = refresher;
        this.fresh = Caffeine.newBuilder().expireAfterWrite(lifetime).maximumSize(10_000).ticker(ticker).build();
    }

    boolean isDue(Object key) { return fresh.getIfPresent(key) == null; }
    CacheRefresher refresher() { return refresher; }

    @Override public void put(Object key, Object value) {
        store.put(key, value);
        fresh.put(key, true);
    }
    @Override public void evict(Object key) {
        fresh.invalidate(key);
        store.evict(key);
    }
    @Override public void clear() {
        fresh.invalidateAll();
        store.clear();
    }
    @Override public String getName() { return store.getName(); }
    @Override public Object getNativeCache() { return store.getNativeCache(); }
    @Override public ValueWrapper get(Object key) { return store.get(key); }
    @Override public <T> T get(Object key, Class<T> type) { return store.get(key, type); }
    @Override public <T> T get(Object key, Callable<T> loader) { return store.get(key, loader); }
}
