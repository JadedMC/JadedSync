/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

/**
 * Runtime bridge exposed by the Paper and Velocity JadedSync plugin instances.
 *
 * <p>Platform integrations can discover the plugin using the platform's plugin
 * manager, cast its instance to this interface, and obtain the platform-neutral
 * API without depending on JadedSync implementation classes.</p>
 */
public interface JadedSyncProvider {
    /** Returns the platform-neutral API owned by the JadedSync plugin. */
    JadedSync getAPI();
}
