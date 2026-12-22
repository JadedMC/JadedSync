/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.platform.paper.integration;

import net.jadedmc.jadedsync.api.integration.NetworkIntegration;
import net.jadedmc.jadedsync.api.server.CurrentInstance;
import org.bukkit.entity.Player;

/** Optional Paper-specific lifecycle and data hooks. All callbacks run on the Paper primary thread. */
public interface PaperIntegration extends NetworkIntegration {
    /** Called after JadedSync has loaded and cached this player's network state. */
    default void onPlayerJoin(final Player player) {}
    /** Called before JadedSync captures the player's final Paper-side state. */
    default void onPlayerQuit(final Player player) {}
    /** Returns this integration's JSON-object player data, or null to leave it unchanged. */
    default String collectPlayerData(final Player player) { return null; }
    /** Called during the backend heartbeat before server integration data is collected. */
    default void onServerHeartbeat(final CurrentInstance instance) {}
    /** Returns this integration's JSON-object backend data, or null to leave it unchanged. */
    default String collectServerData(final CurrentInstance instance) { return null; }
}
