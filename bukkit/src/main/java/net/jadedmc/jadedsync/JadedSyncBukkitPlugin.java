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
package net.jadedmc.jadedsync;

import app.simplecloud.api.CloudApi;
import net.jadedmc.jadedsync.api.JadedSyncAPI;
import net.jadedmc.jadedsync.api.JadedSync;
import net.jadedmc.jadedsync.api.JadedSyncProvider;
import net.jadedmc.jadedsync.platform.paper.PaperJadedSync;
import net.jadedmc.jadedsync.api.integration.IntegrationManager;
import net.jadedmc.jadedsync.api.player.JadedSyncPlayerManager;
import net.jadedmc.jadedsync.api.player.PlayerPersistenceCoordinator;
import net.jadedmc.jadedsync.api.player.JadedSyncPlayer;
import net.jadedmc.jadedsync.api.server.InstanceMonitor;
import net.jadedmc.jadedsync.commands.AbstractCommand;
import net.jadedmc.jadedsync.config.ConfigManager;
import net.jadedmc.jadedsync.config.HookManager;
import net.jadedmc.jadedsync.database.Redis;
import net.jadedmc.jadedsync.protocol.RedisMessage;
import org.bson.Document;
import net.jadedmc.jadedsync.listeners.PlayerJoinListener;
import net.jadedmc.jadedsync.listeners.PlayerQuitListener;
import net.jadedmc.jadedsync.utils.gui.GUIListeners;
import org.bstats.bukkit.Metrics;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.UUID;

public final class JadedSyncBukkitPlugin extends JavaPlugin implements JadedSyncProvider {
    private ConfigManager configManager;
    private HookManager hookManager;
    private InstanceMonitor instanceMonitor;
    private IntegrationManager integrationManager;
    private JadedSyncPlayerManager jadedSyncPlayerManager;
    private Redis redis;
    private PlayerJoinListener playerJoinListener;
    private ExecutorService asyncExecutor;
    private PlayerPersistenceCoordinator playerPersistenceCoordinator;
    private JadedSync api;

    @Override
    public void onEnable() {
        // Plugin startup logic
        asyncExecutor = new ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(256), runnable -> {
                    final Thread thread = new Thread(runnable, "JadedSync-Async");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        playerPersistenceCoordinator = new PlayerPersistenceCoordinator(this, asyncExecutor);
        JadedSyncAPI.initialize(this);
        api = new PaperJadedSync(this);

        this.integrationManager = new IntegrationManager();
        this.jadedSyncPlayerManager = new JadedSyncPlayerManager();

        configManager = new ConfigManager(this);
        hookManager = new HookManager(this);
        redis = new Redis(this);
        instanceMonitor = new InstanceMonitor(this);

        playerJoinListener = new PlayerJoinListener(this);
        getServer().getPluginManager().registerEvents(playerJoinListener, this);
        getServer().getPluginManager().registerEvents(new PlayerQuitListener(this), this);
        getServer().getPluginManager().registerEvents(new GUIListeners(), this);

        AbstractCommand.registerCommands(this);

        // Allow the plugin to send messages to the proxy.
        getServer().getMessenger().registerOutgoingPluginChannel(this, "BungeeCord");

        // Enable bStats.
        new Metrics(this, 26849);
    }

    @Override
    public void onDisable() {
        // Capture final player snapshots on the primary thread before stopping async persistence.
        persistOnlinePlayers();

        // Stop scheduled and instance-monitor work before draining the shared API executor.
        // This prevents monitor callbacks from submitting new work after executor shutdown begins.
        if (instanceMonitor != null) {
            instanceMonitor.close();
        }

        // Drain accepted API work while Redis is still available.
        if (asyncExecutor != null) {
            asyncExecutor.shutdown();
            try {
                if (!asyncExecutor.awaitTermination(10, TimeUnit.SECONDS)) {
                    final var abandonedTasks = asyncExecutor.shutdownNow();
                    getLogger().warning("Timed out draining asynchronous work during shutdown; "
                            + abandonedTasks.size() + " queued task(s) were not started.");
                    if (!asyncExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                        getLogger().warning("Asynchronous workers are still running after forced shutdown.");
                    }
                }
            }
            catch (InterruptedException exception) {
                final var abandonedTasks = asyncExecutor.shutdownNow();
                getLogger().warning("Shutdown interrupted; " + abandonedTasks.size()
                        + " queued asynchronous task(s) were not started.");
                Thread.currentThread().interrupt();
            }
        }

        // Close Redis only after monitor and API work have stopped.
        if (redis != null) {
            try {
                if (instanceMonitor != null && redis.isSet()) {
                    final var current = instanceMonitor.getCurrentInstance();
                    redis.publish("jadedsync", RedisMessage.encode("server.unregister",
                            new Document("name", current.getName())
                                    .append("address", current.getAddress())
                                    .append("port", current.getPort())));
                    redis.del("jadedsync:servers:backend:" + current.getName());
                    redis.del("jadedsync:integrations:servers:" + current.getName());
                }
            }
            catch (RuntimeException exception) {
                getLogger().warning("Unable to remove this instance from Redis during shutdown: " + exception.getMessage());
            }
            finally {
                redis.close();
            }
        }
    }

    /**
     * Captures the latest integration state and queues a session-fenced player snapshot.
     * Must be called on the Paper primary thread.
     * @param playerId UUID of the player to persist.
     */
    public void persistPlayerSnapshot(final UUID playerId) {
        if (jadedSyncPlayerManager == null) return;
        final JadedSyncPlayer player = jadedSyncPlayerManager.getPlayer(playerId);
        if (player == null) return;

        try {
            player.updateIntegrations();
        }
        catch (RuntimeException exception) {
            getLogger().warning("Unable to refresh integration data before persisting "
                    + playerId + ": " + exception.getMessage());
        }

        try {
            player.syncData();
        }
        catch (RuntimeException exception) {
            getLogger().warning("Unable to queue final player snapshot for "
                    + playerId + ": " + exception.getMessage());
        }
    }

    private void persistOnlinePlayers() {
        if (jadedSyncPlayerManager == null) return;
        getServer().getOnlinePlayers().forEach(player -> persistPlayerSnapshot(player.getUniqueId()));
    }

    /** Returns the platform-neutral API for integrations running on Paper. */
    @Override
    public JadedSync getAPI() {
        return api;
    }

    public ConfigManager getConfigManager() {
        return this.configManager;
    }

    public HookManager getHookManager() {
        return this.hookManager;
    }

    public InstanceMonitor getInstanceMonitor() {
        return this.instanceMonitor;
    }

    public IntegrationManager getIntegrationManager() {
        return this.integrationManager;
    }

    /**
     * Invalidates an in-flight player lookup after a disconnect.
     * @param playerId UUID of the disconnecting player.
     */
    public void invalidatePendingPlayerJoin(java.util.UUID playerId) {
        if (playerJoinListener != null) {
            playerJoinListener.invalidatePendingJoin(playerId);
        }
    }

    public PlayerJoinListener getPlayerJoinListener() {
        return this.playerJoinListener;
    }

    public JadedSyncPlayerManager getJadedSyncPlayerManager() {
        return this.jadedSyncPlayerManager;
    }

    public Redis getRedis() {
        return this.redis;
    }

    public PlayerPersistenceCoordinator getPlayerPersistenceCoordinator() {
        return this.playerPersistenceCoordinator;
    }

    /**
     * Gets the bounded executor used by asynchronous public API operations.
     * @return Plugin-owned asynchronous executor.
     */
    public ExecutorService getAsyncExecutor() {
        return this.asyncExecutor;
    }
}
