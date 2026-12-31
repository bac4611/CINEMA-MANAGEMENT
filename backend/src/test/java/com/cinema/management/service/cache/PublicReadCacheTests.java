package com.cinema.management.service.cache;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.cache.concurrent.ConcurrentMapCache;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PublicReadCacheTests {
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final CacheRefresher refresher = new CacheRefresher(transactions, Duration.ofMinutes(30));
    private final AtomicLong time = new AtomicLong();
    private final ConcurrentMapCache redis = new ConcurrentMapCache("test");
    private final PublicReadCache<String> cache = new PublicReadCache<>(
            new RefreshingStore(redis, Duration.ofMinutes(1), refresher, time::get), String.class);
    private final ExecutorService visitors = Executors.newCachedThreadPool();

    @AfterEach
    void stop() {
        visitors.shutdownNow();
        refresher.destroy();
    }

    @Test
    void visitorsNeverWaitForAnExpiredValueAndOnlyOneRefreshRuns() throws Exception {
        assertEquals("old", cache.get("key", () -> "old"));
        assertEquals("old", cache.get("key", () -> fail("Still within its lifetime")));
        expire();
        var release = new CountDownLatch(1);
        var refreshes = new AtomicInteger();
        for (int i = 0; i < 5; i++) {
            assertEquals("old", cache.get("key", () -> {
                refreshes.incrementAndGet();
                await(release);
                return "new";
            }));
        }
        release.countDown();
        eventually("new");
        assertEquals("new", cache.get("key", () -> fail("Fresh again after the refresh")));
        assertEquals(1, refreshes.get());
        verify(transactions).getTransaction(argThat(definition -> definition.isReadOnly()));
    }

    @Test
    void aValueLeftByAnEarlierRunIsShownAndRefreshed() throws Exception {
        redis.put("key", "before the restart");
        assertEquals("before the restart", cache.get("key", () -> "new"));
        eventually("new");
    }

    @Test
    void backgroundWorkRefreshesItselfSoTheQueueStaysFreeForVisitors() throws Exception {
        for (int i = 0; i < 300; i++) redis.put(i, "old");
        var done = new CountDownLatch(1);
        refresher.execute(() -> {
            for (int i = 0; i < 300; i++) cache.get(i, () -> "new");
            done.countDown();
        });
        assertTrue(done.await(5, TimeUnit.SECONDS));
        for (int i = 0; i < 300; i++) assertEquals("new", redis.get(i, String.class));
    }

    @Test
    void aFailedRefreshKeepsTheOldValueAndTheNextVisitorTriesAgain() throws Exception {
        cache.get("key", () -> "old");
        expire();
        var failed = new CountDownLatch(1);
        assertEquals("old", cache.get("key", () -> { failed.countDown(); throw new IllegalStateException("offline"); }));
        assertTrue(failed.await(5, TimeUnit.SECONDS));
        for (int i = 0; i < 100 && !"new".equals(redis.get("key", String.class)); i++) {
            assertEquals("old", cache.get("key", () -> "new"));
            Thread.sleep(20);
        }
        eventually("new");
    }

    @Test
    void aRefreshThatStartedBeforeAnEditNeverBringsTheOldValueBack() throws Exception {
        cache.get("key", () -> "old");
        expire();
        var reading = new CountDownLatch(1); var release = new CountDownLatch(1); var done = new CountDownLatch(1);
        cache.get("key", () -> { reading.countDown(); await(release); return "read before the edit"; });
        assertTrue(reading.await(5, TimeUnit.SECONDS));
        cache.evictAfterCommit("key");
        assertEquals("edited", cache.get("key", () -> "edited"));
        release.countDown();
        refresher.execute(done::countDown);
        assertTrue(done.await(5, TimeUnit.SECONDS));
        Thread.sleep(100);
        assertEquals("edited", redis.get("key", String.class));
    }

    @Test
    void aLoadThatStartedBeforeAnEditIsNeitherStoredNorSharedAfterIt() throws Exception {
        var reading = new CountDownLatch(1); var release = new CountDownLatch(1);
        var early = visitors.submit(() -> cache.get("key", () -> { reading.countDown(); await(release); return "old"; }));
        assertTrue(reading.await(5, TimeUnit.SECONDS));
        cache.clearAfterCommit();
        assertEquals("edited", cache.get("key", () -> "edited"));
        release.countDown();
        assertEquals("old", early.get(5, TimeUnit.SECONDS));
        assertEquals("edited", redis.get("key", String.class));
    }

    @Test
    void simultaneousMissesShareOneLoadAndOtherKeysDoNotWait() throws Exception {
        var reading = new CountDownLatch(1); var release = new CountDownLatch(1);
        var loads = new AtomicInteger();
        Callable<String> visit = () -> cache.get("slow", () -> {
            loads.incrementAndGet(); reading.countDown(); await(release); return "value";
        });
        var waiting = new ArrayList<Future<String>>();
        waiting.add(visitors.submit(visit));
        assertTrue(reading.await(5, TimeUnit.SECONDS));
        for (int i = 0; i < 4; i++) waiting.add(visitors.submit(visit));
        assertEquals("other", visitors.submit(() -> cache.get("other", () -> "other")).get(5, TimeUnit.SECONDS));
        Thread.sleep(100);
        release.countDown();
        for (var visitor : waiting) assertEquals("value", visitor.get(5, TimeUnit.SECONDS));
        assertEquals(1, loads.get());
    }

    @Test
    void aFailedLoadIsReportedAndDoesNotBlockLaterVisitors() {
        assertThrows(IllegalStateException.class, () -> cache.get("key", () -> { throw new IllegalStateException(); }));
        assertEquals("value", cache.get("key", () -> "value"));
    }

    private void expire() { time.addAndGet(Duration.ofMinutes(2).toNanos()); }

    private void eventually(String expected) throws InterruptedException {
        for (int i = 0; i < 250 && !expected.equals(redis.get("key", String.class)); i++) Thread.sleep(20);
        assertEquals(expected, redis.get("key", String.class));
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }
}
