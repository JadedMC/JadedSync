/* This file is part of JadedSync, licensed under the MIT License. */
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

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Loads player state only after the proxy has established this backend session. */
public class PlayerJoinListener implements Listener {
    private final ConcurrentHashMap<UUID, Object> pendingJoins = new ConcurrentHashMap<>();
    private final JadedSyncBukkitPlugin plugin;

    public PlayerJoinListener(@NotNull final JadedSyncBukkitPlugin plugin) {
        this.plugin = plugin;
    }

    /** Invalidates an in-flight lookup when a player disconnects. */
    public void invalidatePendingJoin(@NotNull final UUID playerId) {
        pendingJoins.remove(playerId);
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
        final Object joinToken = new Object();
        pendingJoins.put(playerId, joinToken);
        loadPlayer(player, joinToken, null);
    }

    /**
     * A proxy notification can arrive after Paper's join event. It is authoritative
     * for the target backend and completes the pending load without relying on Pub/Sub timing.
     */
    public void onSessionAvailable(@NotNull final Player player, @NotNull final String sessionToken) {
        final Object joinToken = pendingJoins.get(player.getUniqueId());
        if (joinToken != null && player.isOnline() && plugin.isEnabled()) {
            loadPlayer(player, joinToken, sessionToken);
        }
    }

    private void loadPlayer(final Player player, final Object joinToken, final String suppliedToken) {
        final UUID playerId = player.getUniqueId();
        try {
            CompletableFuture.supplyAsync(() -> {
                String token = suppliedToken;
                if (token == null) {
                    token = plugin.getRedis().get("jadedsync:sessions:" + playerId);
                    final String backend = plugin.getRedis().get("jadedsync:session-backends:" + playerId);
                    final String currentBackend = plugin.getInstanceMonitor().getCurrentInstance().getName();
                    if (token == null || token.isBlank() || !currentBackend.equals(backend)) return null;
                }
                return new LoadedPlayer(JadedSyncAPI.getPlayer(playerId), token);
            }, plugin.getAsyncExecutor()).whenComplete((loadedPlayer, exception) -> {
                if (!plugin.isEnabled()) {
                    pendingJoins.remove(playerId, joinToken);
                    return;
                }
                try {
                    plugin.getServer().getScheduler().runTask(plugin,
                            () -> completeJoin(player, joinToken, loadedPlayer, exception));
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

    private void completeJoin(final Player player, final Object joinToken,
                              final LoadedPlayer loadedPlayer, final Throwable exception) {
        final UUID playerId = player.getUniqueId();
        if (pendingJoins.get(playerId) != joinToken) return;
        if (!plugin.isEnabled() || !player.isOnline()) {
            pendingJoins.remove(playerId, joinToken);
            return;
        }
        if (exception != null) {
            plugin.getLogger().warning("Unable to load JadedSync player data: " + exception.getMessage());
            return;
        }
        // A missing session means Velocity's ServerConnectedEvent has not completed
        // its Redis install yet. Keep the join pending; the player.session event retries it.
        if (loadedPlayer == null) return;
        if (!pendingJoins.remove(playerId, joinToken)) return;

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
    }

    private record LoadedPlayer(JadedSyncPlayer player, String sessionToken) {
    }
}
