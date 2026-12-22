/*
 * This file is part of JadedSync, licensed under the MIT License.
 *
 * Copyright (c) JadedMC
 * Copyright (c) contributors
 */
package net.jadedmc.jadedsync.protocol;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Limits messages waiting to be dispatched onto a platform's main scheduler.
 * Redis Pub/Sub does not provide consumer-side backpressure, so adapters use
 * this limiter to keep scheduler queues bounded during message bursts.
 */
public final class PendingMessageLimiter {
    private final int capacity;
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicBoolean overflowReported = new AtomicBoolean();

    public PendingMessageLimiter(final int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("Capacity must be positive");
        }
        this.capacity = capacity;
    }

    public boolean tryAcquire() {
        while (true) {
            final int current = pending.get();
            if (current >= capacity) {
                return false;
            }
            if (pending.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    public void release() {
        final int remaining = pending.decrementAndGet();
        if (remaining < 0) {
            pending.incrementAndGet();
            throw new IllegalStateException("No pending message permit to release");
        }
        if (remaining < capacity) {
            overflowReported.set(false);
        }
    }

    /** Returns true only once per continuous overload period. */
    public boolean shouldLogOverflow() {
        return overflowReported.compareAndSet(false, true);
    }

    public int pendingCount() {
        return pending.get();
    }
}
