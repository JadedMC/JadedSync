/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api.integration;

/**
 * A platform-neutral integration registered with JadedSync.
 *
 * <p>Implementations must return a stable identifier. Identifiers are
 * case-sensitive and may contain letters, digits, dots, underscores, hyphens,
 * and colons. Message callbacks are isolated from other integrations.</p>
 */
public interface NetworkIntegration {
    /** Stable identifier used for registration and Redis message routing. */
    String id();

    /**
     * Receives a message published for this integration.
     *
     * <p>On Paper this callback runs on the primary server thread. On Velocity
     * it runs on JadedSync's bounded API worker. Implementations must not
     * assume a shared thread model across platforms.</p>
     *
     * @param message message payload
     */
    default void onMessage(String message) {}
}
