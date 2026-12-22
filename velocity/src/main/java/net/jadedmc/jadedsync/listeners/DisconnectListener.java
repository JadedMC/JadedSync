/*
 * This file is part of JadedSync, licensed under the MIT License.
 *
 * Copyright (c) JadedMC
 * Copyright (c) contributors
 */
package net.jadedmc.jadedsync.listeners;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.proxy.Player;
import net.jadedmc.jadedsync.JadedSyncVelocityPlugin;
import org.jetbrains.annotations.NotNull;

/** Removes only the session that was current when this proxy disconnect occurred. */
public final class DisconnectListener {
    private final JadedSyncVelocityPlugin plugin;

    public DisconnectListener(final JadedSyncVelocityPlugin plugin) {
        this.plugin = plugin;
    }

    @Subscribe
    public void onDisconnect(@NotNull final DisconnectEvent event) {
        final Player player = event.getPlayer();
        if (plugin.getAPI() instanceof net.jadedmc.jadedsync.platform.velocity.VelocityJadedSync api) {
            api.onPlayerDisconnect(player).exceptionally(failure -> {
                plugin.getLogger().warn("Unable to dispatch Velocity integration disconnect hooks for {}: {}",
                        player.getUniqueId(), failure.getMessage());
                return null;
            });
        }
        final String token = plugin.removePlayerSession(player);
        plugin.getRedis().deletePlayerSessionAsync(player.getUniqueId(), token);
    }
}
