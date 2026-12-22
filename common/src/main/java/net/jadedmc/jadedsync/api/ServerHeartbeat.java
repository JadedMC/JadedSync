/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

/**
 * Shared heartbeat freshness policy for backend discovery.
 */
public final class ServerHeartbeat {
    public static final long MAX_AGE_MILLIS = 90_000L;
    public static final long MAX_FUTURE_SKEW_MILLIS = 30_000L;

    private ServerHeartbeat() { }

    /**
     * Returns whether a heartbeat is missing, expired, or implausibly ahead
     * of the local clock. The same policy is used by Paper and Velocity.
     */
    public static boolean isStale(final long heartbeat, final long now) {
        return heartbeat <= 0
                || heartbeat < now - MAX_AGE_MILLIS
                || heartbeat > now + MAX_FUTURE_SKEW_MILLIS;
    }
}
