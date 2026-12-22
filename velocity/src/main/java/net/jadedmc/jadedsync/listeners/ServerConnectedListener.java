/*
 * This file is part of JadedSync, licensed under the MIT License.
 *
 * Copyright (c) JadedMC
 * Copyright (c) contributors
 */
package net.jadedmc.jadedsync.listeners;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.proxy.Player;
import net.jadedmc.jadedsync.JadedSyncVelocityPlugin;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/** Issues a fresh fencing token for every successful backend connection. */
public final class ServerConnectedListener {
    private final JadedSyncVelocityPlugin plugin;

    public ServerConnectedListener(final JadedSyncVelocityPlugin plugin) {
        this.plugin = plugin;
    }

    @Subscribe
    public void onServerConnected(@NotNull final ServerConnectedEvent event) {
        final Player player = event.getPlayer();
        final String backend = event.getServer().getServerInfo().getName();
        final String token = UUID.randomUUID().toString();
        plugin.getLogger().info("Establishing JadedSync session for player " + player.getUniqueId()
                + " on backend '" + backend + "'");
        plugin.setPlayerSession(player, token);
        plugin.getRedis().installPlayerSessionAsync(player.getUniqueId(), token, backend, () -> {
            if (plugin.getAPI() instanceof net.jadedmc.jadedsync.platform.velocity.VelocityJadedSync api) {
                api.onPlayerServerConnected(player, event.getServer(), token).exceptionally(failure -> {
                    plugin.getLogger().warn("Unable to dispatch Velocity integration hooks for {}: {}",
                            player.getUniqueId(), failure.getMessage());
                    return null;
                });
            }
        });
    }
}
