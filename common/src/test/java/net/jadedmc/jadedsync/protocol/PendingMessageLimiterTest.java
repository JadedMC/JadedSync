/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.protocol;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class PendingMessageLimiterTest {
    @Test
    void enforcesCapacityAndAllowsReuseAfterRelease() {
        PendingMessageLimiter limiter = new PendingMessageLimiter(2);

        assertTrue(limiter.tryAcquire());
        assertTrue(limiter.tryAcquire());
        assertFalse(limiter.tryAcquire());
        assertEquals(2, limiter.pendingCount());
        assertTrue(limiter.shouldLogOverflow());
        assertFalse(limiter.shouldLogOverflow());

        limiter.release();
        assertEquals(1, limiter.pendingCount());
        assertTrue(limiter.shouldLogOverflow());
        assertTrue(limiter.tryAcquire());
        assertFalse(limiter.tryAcquire());

        limiter.release();
        limiter.release();
        assertEquals(0, limiter.pendingCount());
        assertTrue(limiter.tryAcquire());
        limiter.release();
    }

    @Test
    void concurrentAcquisitionsNeverExceedCapacity() throws Exception {
        int capacity = 16;
        int workers = 128;
        PendingMessageLimiter limiter = new PendingMessageLimiter(capacity);
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Boolean> acquired = java.util.Collections.synchronizedList(new ArrayList<>());

        try {
            for (int i = 0; i < workers; i++) {
                executor.execute(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        acquired.add(limiter.tryAcquire());
                    }
                    catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            executor.shutdown();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));

            assertEquals(capacity, acquired.stream().filter(Boolean::booleanValue).count());
            assertEquals(capacity, limiter.pendingCount());
        }
        finally {
            executor.shutdownNow();
            while (limiter.pendingCount() > 0) {
                limiter.release();
            }
        }
    }

    @Test
    void rejectsInvalidCapacityAndUnmatchedRelease() {
        assertThrows(IllegalArgumentException.class, () -> new PendingMessageLimiter(0));
        PendingMessageLimiter limiter = new PendingMessageLimiter(1);
        assertThrows(IllegalStateException.class, limiter::release);
        assertEquals(0, limiter.pendingCount());
    }
}
