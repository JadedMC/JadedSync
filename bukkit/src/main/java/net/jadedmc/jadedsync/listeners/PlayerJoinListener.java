/* This file is part of JadedSync, licensed under the MIT License. */
package net.jadedmc.jadedsync.listeners;

import net.jadedmc.jadedsync.JadedSyncBukkitPlugin;
import net.jadedmc.jadedsync.api.JadedSyncAPI;
import net.jadedmc.jadedsync.api.player.JadedSyncPlayer;
import net.jadedmc.jadedsync.platform.paper.PaperJadedSync;
import net.jadedmc.jadedsync.api.server.InstanceStatus;
import net.jadedmc.jadedsync.protocol.PendingPlayerJoins;
import net.jadedmc.jadedsync.utils.chat.ChatUtils;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Loads player state only after the proxy has established this backend session. */
public class PlayerJoinListener implements Listener {
    private static final int MAX_LOOKUP_RETRIES = 3;
    private static final int MAX_SESSION_WAIT_RETRIES = 30;
    private static final long LOOKUP_RETRY_DELAY_TICKS = 20L;

    private final PendingPlayerJoins pendingJoins = new PendingPlayerJoins();
    private final JadedSyncBukkitPlugin plugin;

    public PlayerJoinListener(@NotNull final JadedSyncBukkitPlugin plugin) {
        this.plugin = plugin;
    }

    /** Invalidates an in-flight lookup when a player disconnects. */
    public void invalidatePendingJoin(@NotNull final UUID playerId) {
        pendingJoins.invalidate(playerId);
    }

    @EventHandler
    public void onJoin(@NotNull final PlayerJoinEvent event) {
        final Player player = event.getPlayer();
        if (!plugin.getRedis().isSet()) {
            if (player.hasPermission("jadedsync.admin")) {
                ChatUtils.chat(player, "<secondary>JadedSync has not been properly configured! Make sure Redis is enabled in the config.yml.");
            }
            return;
        }

        if (plugin.getServer().getOnlinePlayers().size() == plugin.getServer().getMaxPlayers()) {
            plugin.getInstanceMonitor().getCurrentInstance().setStatus(InstanceStatus.FULL);
        }

        final UUID playerId = player.getUniqueId();
        final Object joinToken = pendingJoins.begin(playerId);
        loadPlayer(player, joinToken, 0, 0);
    }

    /**
     * A proxy notification can arrive after Paper's join event. It is authoritative
     * for the target backend and completes the pending load without relying on Pub/Sub timing.
     */
    public void onSessionAvailable(@NotNull final Player player, @NotNull final String sessionToken) {
        final UUID playerId = player.getUniqueId();
        final Object joinToken = pendingJoins.current(playerId);
        if (!player.isOnline() || !plugin.isEnabled()) return;
        if (joinToken != null) {
            loadPlayer(player, joinToken, 0, 0);
            return;
        }

        // Existing local sessions can also receive delayed/reordered notifications.
        // Verify the token off-thread before mutating the live player object.
        try {
            CompletableFuture.supplyAsync(() -> {
                // MGET reads both keys in one Redis command, so a backend transfer
                // cannot produce a token/backend pair from different session versions.
                final java.util.Map<String, String> session = plugin.getRedis().getMany(java.util.List.of(
                        "jadedsync:sessions:" + playerId,
                        "jadedsync:session-backends:" + playerId));
                final String currentBackend = plugin.getInstanceMonitor().getCurrentInstance().getName();
                return sessionToken.equals(session.get("jadedsync:sessions:" + playerId))
                        && currentBackend.equals(session.get("jadedsync:session-backends:" + playerId));
            }, plugin.getAsyncExecutor()).whenComplete((isCurrent, exception) -> {
                if (exception != null || !Boolean.TRUE.equals(isCurrent) || !plugin.isEnabled()) return;
                try {
                    plugin.getServer().getScheduler().runTask(plugin, () -> {
                        if (!plugin.isEnabled() || !player.isOnline()) return;
                        // A join that began while Redis verification was in flight owns
                        // the next state transition; do not mutate the previous cache entry.
                        if (pendingJoins.current(playerId) != null) return;
                        final JadedSyncPlayer localPlayer = plugin.getJadedSyncPlayerManager().getPlayer(playerId);
                        if (localPlayer != null && localPlayer.toPlayer() == player) {
                            localPlayer.bindSessionToken(sessionToken);
                            localPlayer.syncData();
                        }
                    });
                }
                catch (RuntimeException ignored) {
                    // Plugin shutdown may reject the completion task.
                }
            });
        }
        catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Plugin shutdown may reject the verification task.
        }
    }

    private void loadPlayer(final Player player, final Object joinToken,
                            final int retryAttempt, final int sessionWaitAttempt) {
        final UUID playerId = player.getUniqueId();
        try {
            CompletableFuture.supplyAsync(() -> {
                // Pub/Sub notifications may be delayed or reordered. Always confirm the
                // supplied token against Redis before loading or binding player state.
                // Read the fencing token and backend atomically. Separate GETs could
                // straddle a proxy transfer and observe values from different sessions.
                final java.util.Map<String, String> session = plugin.getRedis().getMany(java.util.List.of(
                        "jadedsync:sessions:" + playerId,
                        "jadedsync:session-backends:" + playerId));
                final String token = session.get("jadedsync:sessions:" + playerId);
                final String backend = session.get("jadedsync:session-backends:" + playerId);
                final String currentBackend = plugin.getInstanceMonitor().getCurrentInstance().getName();
                if (token == null || token.isBlank() || !currentBackend.equals(backend)) return null;
                return new LoadedPlayer(JadedSyncAPI.getPlayer(playerId), token);
            }, plugin.getAsyncExecutor()).whenComplete((loadedPlayer, exception) -> {
                if (!plugin.isEnabled()) {
                    pendingJoins.complete(playerId, joinToken);
                    return;
                }
                try {
                    plugin.getServer().getScheduler().runTask(plugin,
                            () -> completeJoin(player, joinToken, loadedPlayer, exception,
                                    retryAttempt, sessionWaitAttempt));
                }
                catch (RuntimeException exceptionDuringShutdown) {
                    pendingJoins.complete(playerId, joinToken);
                    plugin.getLogger().fine("Skipping player load because the plugin is shutting down.");
                }
            });
        }
        catch (java.util.concurrent.RejectedExecutionException rejected) {
            pendingJoins.complete(playerId, joinToken);
            plugin.getLogger().warning("Unable to queue player data lookup for " + playerId + ": "
                    + rejected.getMessage());
        }
    }

    private void completeJoin(final Player player, final Object joinToken,
                              final LoadedPlayer loadedPlayer, final Throwable exception,
                              final int retryAttempt, final int sessionWaitAttempt) {
        final UUID playerId = player.getUniqueId();
        if (!pendingJoins.isCurrent(playerId, joinToken)) return;
        if (!plugin.isEnabled() || !player.isOnline()) {
            pendingJoins.complete(playerId, joinToken);
            return;
        }
        if (exception != null) {
            if (retryAttempt < MAX_LOOKUP_RETRIES) {
                plugin.getLogger().warning("Unable to load JadedSync player data; retrying ("
                        + (retryAttempt + 1) + "/" + MAX_LOOKUP_RETRIES + "): " + exception.getMessage());
                try {
                    plugin.getServer().getScheduler().runTaskLater(plugin,
                            () -> {
                                if (pendingJoins.isCurrent(playerId, joinToken) && player.isOnline() && plugin.isEnabled()) {
                                    loadPlayer(player, joinToken, retryAttempt + 1, sessionWaitAttempt);
                                }
                            }, LOOKUP_RETRY_DELAY_TICKS);
                }
                catch (RuntimeException schedulingFailure) {
                    pendingJoins.complete(playerId, joinToken);
                    plugin.getLogger().warning("Unable to schedule player data lookup retry: "
                            + schedulingFailure.getMessage());
                }
            }
            else {
                pendingJoins.complete(playerId, joinToken);
                plugin.getLogger().warning("Player data lookup exhausted retries for " + playerId);
            }
            return;
        }
        // Pub/Sub is transient: if Paper was disconnected when Velocity published
        // player.session, no notification will arrive to resume this join. Poll the
        // authoritative session keys with bounded retries rather than waiting forever.
        if (loadedPlayer == null) {
            if (sessionWaitAttempt < MAX_SESSION_WAIT_RETRIES) {
                try {
                    plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                        if (pendingJoins.isCurrent(playerId, joinToken) && player.isOnline() && plugin.isEnabled()) {
                            loadPlayer(player, joinToken, retryAttempt, sessionWaitAttempt + 1);
                        }
                    }, LOOKUP_RETRY_DELAY_TICKS);
                }
                catch (RuntimeException schedulingFailure) {
                    pendingJoins.complete(playerId, joinToken);
                    plugin.getLogger().warning("Unable to schedule session lookup retry: "
                            + schedulingFailure.getMessage());
                }
            }
            else {
                pendingJoins.complete(playerId, joinToken);
                plugin.getLogger().warning("Player session did not become available within "
                        + MAX_SESSION_WAIT_RETRIES + " seconds for " + playerId);
            }
            return;
        }
        if (!pendingJoins.complete(playerId, joinToken)) return;

        final JadedSyncPlayer jadedSyncPlayer = loadedPlayer.player();
        final String sessionToken = loadedPlayer.sessionToken();
        if (jadedSyncPlayer == null) {
            final JadedSyncPlayer newPlayer = new JadedSyncPlayer(plugin, player, sessionToken);
            plugin.getJadedSyncPlayerManager().addPlayer(newPlayer);
            plugin.getIntegrationManager().getIntegrations()
                    .forEach(integration -> integration.onPlayerJoin(newPlayer));
            newPlayer.syncData();
            if (plugin.getAPI() instanceof PaperJadedSync paperApi) paperApi.onPlayerJoin(player);
        }
        else {
            jadedSyncPlayer.bindSessionToken(sessionToken);
            jadedSyncPlayer.setServer(plugin.getInstanceMonitor().getCurrentInstance().getName());
            plugin.getJadedSyncPlayerManager().addPlayer(jadedSyncPlayer);
            plugin.getIntegrationManager().getIntegrations()
                    .forEach(integration -> integration.onPlayerJoin(jadedSyncPlayer));
            jadedSyncPlayer.updateIntegrations();
            jadedSyncPlayer.syncData();
            if (plugin.getAPI() instanceof PaperJadedSync paperApi) paperApi.onPlayerJoin(player);
        }
    }

    private record LoadedPlayer(JadedSyncPlayer player, String sessionToken) {
    }
}
