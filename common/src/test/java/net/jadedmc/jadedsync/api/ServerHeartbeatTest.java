/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ServerHeartbeatTest {
    private static final long NOW = 1_800_000_000_000L;

    @Test
    void acceptsFreshHeartbeatAndBoundaryValues() {
        assertFalse(ServerHeartbeat.isStale(NOW, NOW));
        assertFalse(ServerHeartbeat.isStale(NOW - ServerHeartbeat.MAX_AGE_MILLIS, NOW));
        assertFalse(ServerHeartbeat.isStale(NOW + ServerHeartbeat.MAX_FUTURE_SKEW_MILLIS, NOW));
    }

    @Test
    void rejectsMissingExpiredAndImplausiblyFutureHeartbeats() {
        assertTrue(ServerHeartbeat.isStale(0, NOW));
        assertTrue(ServerHeartbeat.isStale(-1, NOW));
        assertTrue(ServerHeartbeat.isStale(NOW - ServerHeartbeat.MAX_AGE_MILLIS - 1, NOW));
        assertTrue(ServerHeartbeat.isStale(NOW + ServerHeartbeat.MAX_FUTURE_SKEW_MILLIS + 1, NOW));
    }
}
