package com.cinema.management.service.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.function.Supplier;

/** Redis failures must not prevent public reads or undo an already committed write. */
public final class PublicReadCache<T> {
    private static final Logger log = LoggerFactory.getLogger(PublicReadCache.class);
    private final Cache store;
    private final Class<T> type;

    public PublicReadCache(Cache store, Class<T> type) {
        this.store = store;
        this.type = type;
    }

    public T get(Object key, Supplier<T> load) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()) return load.get();
        return cached(key, load);
    }

    // Coalesces misses within this instance; not a distributed lock.
    private synchronized T cached(Object key, Supplier<T> load) {
        try {
            T value = store.get(key, type);
            if (value != null) return value;
        } catch (RuntimeException exception) {
            warn("read", exception);
            return load.get();
        }
        T value = load.get();
        try {
            store.put(key, value);
        } catch (RuntimeException exception) {
            warn("write", exception);
        }
        return value;
    }

    public void evictAfterCommit(Object key) {
        afterCommit(() -> evict(key));
    }

    public void clearAfterCommit() {
        afterCommit(this::clear);
    }

    private synchronized void evict(Object key) {
        try { store.evict(key); }
        catch (RuntimeException exception) { warn("eviction; stale data may remain until TTL expires", exception); }
    }

    private synchronized void clear() {
        try { store.clear(); }
        catch (RuntimeException exception) { warn("invalidation; stale data may remain until TTL expires", exception); }
    }

    private void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { action.run(); }
            });
        } else action.run();
    }

    private void warn(String operation, RuntimeException exception) {
        log.warn("Public cache {} {} failed ({}); database remains authoritative",
                store.getName(), operation, exception.getClass().getSimpleName());
    }
}
