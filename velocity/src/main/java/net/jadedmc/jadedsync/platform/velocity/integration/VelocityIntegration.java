/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.platform.velocity.integration;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.jadedmc.jadedsync.api.integration.NetworkIntegration;

/** Optional Velocity-specific lifecycle and data hooks. Callbacks run on JadedSync's bounded API worker. */
public interface VelocityIntegration extends NetworkIntegration {
    /** Called after the proxy has installed the player's new session in Redis. */
    default void onPlayerServerConnected(final Player player, final RegisteredServer server) {}
    /** Called when the player disconnects from the proxy. */
    default void onPlayerDisconnect(final Player player) {}
    /** Returns this integration's JSON-object player data, or null to leave it unchanged. */
    default String collectPlayerData(final Player player) { return null; }
    /** Returns this integration's JSON-object backend data, or null to leave it unchanged. */
    default String collectServerData(final RegisteredServer server) { return null; }
}
