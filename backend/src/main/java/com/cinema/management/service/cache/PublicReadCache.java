package com.cinema.management.service.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Set;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Redis failures must not prevent public reads or undo an already committed write. */
public final class PublicReadCache<T> {
    private static final Logger log = LoggerFactory.getLogger(PublicReadCache.class);
    private final Cache store;
    private final Class<T> type;
    private final ConcurrentMap<Object, CompletableFuture<T>> loading = new ConcurrentHashMap<>();
    private final Set<Object> refreshing = ConcurrentHashMap.newKeySet();
    // Guarded by this. Counts evictions, so a value read before one is never stored after it.
    private long evictions;

    public PublicReadCache(Cache store, Class<T> type) {
        this.store = store;
        this.type = type;
    }

    public T get(Object key, Supplier<T> load) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()) return load.get();
        T value;
        try {
            value = store.get(key, type);
        } catch (RuntimeException exception) {
            warn("read", exception);
            return loadOnce(key, load, false);
        }
        if (value == null) return loadOnce(key, load, true);
        if (store instanceof RefreshingStore due && due.isDue(key)) refresh(key, load, due.refresher());
        return value;
    }

    /** Visitors who need the same missing value share one load. Within this instance; not a distributed lock. */
    private T loadOnce(Object key, Supplier<T> load, boolean publish) {
        var mine = new CompletableFuture<T>();
        var running = loading.putIfAbsent(key, mine);
        if (running != null) {
            try {
                return running.join();
            } catch (CompletionException failedForTheOther) {
                return load.get();
            }
        }
        try {
            long before = evictions();
            T value = load.get();
            if (publish) publish(key, value, before);
            mine.complete(value);
            return value;
        } catch (Throwable failure) {
            mine.completeExceptionally(failure);
            throw failure;
        } finally {
            loading.remove(key, mine);
        }
    }

    /** The visitor already has the previous value; a failed refresh is tried again by the next one. */
    private void refresh(Object key, Supplier<T> load, CacheRefresher refresher) {
        if (!refreshing.add(key)) return;
        try {
            refresher.execute(() -> {
                try {
                    long before = evictions();
                    publish(key, refresher.read(load), before);
                } catch (RuntimeException exception) {
                    warn("refresh", exception);
                } finally {
                    refreshing.remove(key);
                }
            });
        } catch (RejectedExecutionException busy) {
            refreshing.remove(key);
        }
    }

    private synchronized long evictions() { return evictions; }

    private synchronized void publish(Object key, T value, long before) {
        if (evictions != before) return;
        try {
            store.put(key, value);
        } catch (RuntimeException exception) {
            warn("write", exception);
        }
    }

    public void evictAfterCommit(Object key) {
        afterCommit(() -> evict(key));
    }

    public void clearAfterCommit() {
        afterCommit(this::clear);
    }

    private synchronized void evict(Object key) {
        evictions++;
        loading.remove(key);
        try { store.evict(key); }
        catch (RuntimeException exception) { warn("eviction; stale data may remain until TTL expires", exception); }
    }

    private synchronized void clear() {
        evictions++;
        loading.clear();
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
