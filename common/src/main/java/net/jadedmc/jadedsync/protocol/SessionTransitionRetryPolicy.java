/*
 * This file is part of JadedSync, licensed under the MIT License.
 *
 * Copyright (c) JadedMC
 * Copyright (c) contributors
 */
package net.jadedmc.jadedsync.protocol;

/**
 * Shared bounds and backoff policy for asynchronous proxy session transitions.
 * Queue retries are delayed so a saturated worker can make progress; Redis retries
 * happen inline on the ordered worker so later session transitions cannot overtake them.
 */
public final class SessionTransitionRetryPolicy {
    public static final int MAX_QUEUE_RETRIES = 3;
    public static final int MAX_REDIS_ATTEMPTS = 4;

    private static final long INITIAL_BACKOFF_MILLIS = 250L;

    private SessionTransitionRetryPolicy() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** Returns whether another delayed queue submission is permitted. */
    public static boolean shouldRetryQueueSubmission(final int retryAttempt) {
        return retryAttempt >= 0 && retryAttempt < MAX_QUEUE_RETRIES;
    }

    /** Returns the backoff before a queue resubmission, for retry attempts starting at zero. */
    public static long queueRetryDelayMillis(final int retryAttempt) {
        validateQueueRetryAttempt(retryAttempt);
        return INITIAL_BACKOFF_MILLIS << retryAttempt;
    }

    /** Returns the backoff before a Redis retry, for failed attempts starting at zero. */
    public static long redisRetryDelayMillis(final int failedAttempt) {
        if (failedAttempt < 0 || failedAttempt >= MAX_REDIS_ATTEMPTS - 1) {
            throw new IllegalArgumentException("Redis retry attempt is outside the retry range");
        }
        return INITIAL_BACKOFF_MILLIS << failedAttempt;
    }

    private static void validateQueueRetryAttempt(final int retryAttempt) {
        if (retryAttempt < 0 || retryAttempt >= MAX_QUEUE_RETRIES) {
            throw new IllegalArgumentException("Queue retry attempt is outside the retry range");
        }
    }
}
