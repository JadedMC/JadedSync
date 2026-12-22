/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.protocol;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SessionTransitionRetryPolicyTest {
    @Test
    void queueRetriesAreBoundedAndUseExponentialBackoff() {
        assertTrue(SessionTransitionRetryPolicy.shouldRetryQueueSubmission(0));
        assertTrue(SessionTransitionRetryPolicy.shouldRetryQueueSubmission(1));
        assertTrue(SessionTransitionRetryPolicy.shouldRetryQueueSubmission(2));
        assertFalse(SessionTransitionRetryPolicy.shouldRetryQueueSubmission(3));
        assertFalse(SessionTransitionRetryPolicy.shouldRetryQueueSubmission(-1));

        assertEquals(250L, SessionTransitionRetryPolicy.queueRetryDelayMillis(0));
        assertEquals(500L, SessionTransitionRetryPolicy.queueRetryDelayMillis(1));
        assertEquals(1_000L, SessionTransitionRetryPolicy.queueRetryDelayMillis(2));
        assertThrows(IllegalArgumentException.class,
                () -> SessionTransitionRetryPolicy.queueRetryDelayMillis(3));
        assertThrows(IllegalArgumentException.class,
                () -> SessionTransitionRetryPolicy.queueRetryDelayMillis(-1));
    }

    @Test
    void redisRetriesAreBoundedAndUseExponentialBackoff() {
        assertEquals(4, SessionTransitionRetryPolicy.MAX_REDIS_ATTEMPTS);
        assertEquals(250L, SessionTransitionRetryPolicy.redisRetryDelayMillis(0));
        assertEquals(500L, SessionTransitionRetryPolicy.redisRetryDelayMillis(1));
        assertEquals(1_000L, SessionTransitionRetryPolicy.redisRetryDelayMillis(2));
        assertThrows(IllegalArgumentException.class,
                () -> SessionTransitionRetryPolicy.redisRetryDelayMillis(3));
        assertThrows(IllegalArgumentException.class,
                () -> SessionTransitionRetryPolicy.redisRetryDelayMillis(-1));
    }
}
