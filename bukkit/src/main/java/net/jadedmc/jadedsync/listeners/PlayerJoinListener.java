/*
 * This file is part of JadedSync, licensed under the MIT License.
 *
 *  Copyright (c) JadedMC
 *  Copyright (c) contributors
 *
 *  Permission is hereby granted, free of charge, to any person obtaining a copy
 *  of this software and associated documentation files (the "Software"), to deal
 *  in the Software without restriction, including without limitation the rights
 *  to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 *  copies of the Software, and to permit persons to whom the Software is
 *  furnished to do so, subject to the following conditions:
 *
 *  The above copyright notice and this permission notice shall be included in all
 *  copies or substantial portions of the Software.
 *
 *  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 *  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 *  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 *  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 *  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 *  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 *  SOFTWARE.
 */
package net.jadedmc.jadedsync.listeners;

import net.jadedmc.jadedsync.JadedSyncBukkitPlugin;
import net.jadedmc.jadedsync.api.JadedSyncAPI;
import net.jadedmc.jadedsync.api.player.JadedSyncPlayer;
import net.jadedmc.jadedsync.api.server.InstanceStatus;
import net.jadedmc.jadedsync.utils.chat.ChatUtils;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.jetbrains.annotations.NotNull;

public class PlayerJoinListener implements Listener {
    // Identifies the active asynchronous lookup for each connection session.
    private final java.util.concurrent.ConcurrentHashMap<java.util.UUID, Object> pendingJoins =
            new java.util.concurrent.ConcurrentHashMap<>();

    private final JadedSyncBukkitPlugin plugin;

    public PlayerJoinListener(@NotNull final JadedSyncBukkitPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Invalidates a pending lookup when a player disconnects.
     * @param playerId UUID of the disconnecting player.
     */
    public void invalidatePendingJoin(@NotNull final java.util.UUID playerId) {
        pendingJoins.remove(playerId);
    }

    @EventHandler
    public void onJoin(@NotNull final PlayerJoinEvent event) {
        final Player player = event.getPlayer();

        // Exit if Redis is not set up.
        if (!plugin.getRedis().isSet()) {
            if (player.hasPermission("jadedsync.admin")) {
                ChatUtils.chat(player, "<secondary>JadedSync has not been properly configured! Make sure Redis is enabled in the config.yml.");
            }
            return;
        }

        // Mark the server as full if it reaches capacity.
        if (plugin.getServer().getOnlinePlayers().size() == plugin.getServer().getMaxPlayers()) {
            plugin.getInstanceMonitor().getCurrentInstance().setStatus(InstanceStatus.FULL);
        }

        final java.util.UUID playerId = player.getUniqueId();
        final Object joinToken = new Object();
        pendingJoins.put(playerId, joinToken);

        try {
            java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                // Redis session state is authoritative; Pub/Sub may be delayed or disconnected.
                final String sessionToken = plugin.getRedis().get("jadedsync:sessions:" + playerId);
                if (sessionToken == null || sessionToken.isBlank()) return null;
                return new LoadedPlayer(JadedSyncAPI.getPlayer(playerId), sessionToken);
            }, plugin.getAsyncExecutor()).whenComplete((loadedPlayer, exception) -> {
                // A Redis lookup may finish after the player has quit and rejoined.
                if (!plugin.isEnabled()) {
                    pendingJoins.remove(playerId, joinToken);
                    return;
                }

                try {
                    plugin.getServer().getScheduler().runTask(plugin, () -> {
                        // Only the newest connection session may install cached player state.
                        if (pendingJoins.get(playerId) != joinToken) {
                            return;
                        }
                        pendingJoins.remove(playerId, joinToken);

                        if (!plugin.isEnabled() || !player.isOnline()) {
                            return;
                        }

                        if (exception != null) {
                            plugin.getLogger().warning("Unable to load JadedSync player data: " + exception.getMessage());
                            return;
                        }
                        if (loadedPlayer == null) {
                            plugin.getLogger().warning("Skipping player data load for " + playerId
                                    + ": Velocity has not installed an active session token");
                            return;
                        }

                        final JadedSyncPlayer jadedSyncPlayer = loadedPlayer.player();
                        final String sessionToken = loadedPlayer.sessionToken();
                        if (jadedSyncPlayer == null) {
                            final JadedSyncPlayer newPlayer = new JadedSyncPlayer(plugin, player, sessionToken);
                            plugin.getJadedSyncPlayerManager().addPlayer(newPlayer);
                            plugin.getIntegrationManager().getIntegrations()
                                    .forEach(integration -> integration.onPlayerJoin(newPlayer));
                            newPlayer.syncData();
                        }
                        else {
                            jadedSyncPlayer.bindSessionToken(sessionToken);
                            jadedSyncPlayer.setServer(plugin.getInstanceMonitor().getCurrentInstance().getName());
                            plugin.getJadedSyncPlayerManager().addPlayer(jadedSyncPlayer);
                            plugin.getIntegrationManager().getIntegrations()
                                    .forEach(integration -> integration.onPlayerJoin(jadedSyncPlayer));
                            jadedSyncPlayer.updateIntegrations();
                            jadedSyncPlayer.syncData();
                        }
                    });
                }
                catch (RuntimeException exceptionDuringShutdown) {
                    pendingJoins.remove(playerId, joinToken);
                    plugin.getLogger().fine("Skipping player load because the plugin is shutting down.");
                }
            });
        }
        catch (java.util.concurrent.RejectedExecutionException rejected) {
            pendingJoins.remove(playerId, joinToken);
            plugin.getLogger().warning("Unable to queue player data lookup for " + playerId + ": "
                    + rejected.getMessage());
        }
    }

    private record LoadedPlayer(JadedSyncPlayer player, String sessionToken) {
    }
}
