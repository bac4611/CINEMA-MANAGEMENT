package com.cinema.management.service.cache;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Reloads expired public data in the background, so that no visitor waits for the database. */
@Component
public class CacheRefresher implements Executor, DisposableBean {
    // Few threads, so refreshing never takes most of the database connections from customers.
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(100), Worker::new);
    private final TransactionTemplate reading;
    private final Duration staleFor;

    public CacheRefresher(PlatformTransactionManager transactions,
                          @Value("${cinema.cache.stale-for:30m}") Duration staleFor) {
        if (staleFor.isNegative()) throw new IllegalArgumentException("cinema.cache.stale-for must not be negative");
        this.reading = new TransactionTemplate(transactions);
        this.reading.setReadOnly(true);
        this.staleFor = staleFor;
        workers.allowCoreThreadTimeOut(true);
    }

    /** How long after its lifetime a value may still be shown while a newer one is being loaded. */
    public Duration staleFor() { return staleFor; }

    /**
     * Throws RejectedExecutionException when too much is waiting already. Work that already runs in the background
     * refreshes what it needs itself, so preparing many movies never fills the queue that visitors rely on.
     */
    @Override
    public void execute(Runnable refresh) {
        if (Thread.currentThread() instanceof Worker) refresh.run();
        else workers.execute(refresh);
    }

    public <T> T read(Supplier<T> load) { return reading.execute(status -> load.get()); }

    @Override
    public void destroy() { workers.shutdownNow(); }

    private static final class Worker extends Thread {
        Worker(Runnable work) {
            super(work, "cache-refresh");
            setDaemon(true);
        }
    }
}
