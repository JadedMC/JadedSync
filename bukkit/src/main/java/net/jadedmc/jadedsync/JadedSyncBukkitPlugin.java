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
import net.jadedmc.jadedsync.api.integration.IntegrationManager;
import net.jadedmc.jadedsync.api.player.JadedSyncPlayerManager;
import net.jadedmc.jadedsync.api.server.InstanceMonitor;
import net.jadedmc.jadedsync.commands.AbstractCommand;
import net.jadedmc.jadedsync.config.ConfigManager;
import net.jadedmc.jadedsync.config.HookManager;
import net.jadedmc.jadedsync.database.Redis;
import net.jadedmc.jadedsync.database.RedisMessage;
import org.bson.Document;
import net.jadedmc.jadedsync.listeners.PlayerJoinListener;
import net.jadedmc.jadedsync.listeners.PlayerQuitListener;
import net.jadedmc.jadedsync.utils.gui.GUIListeners;
import org.bstats.bukkit.Metrics;
import org.bukkit.plugin.java.JavaPlugin;

public final class JadedSyncBukkitPlugin extends JavaPlugin {
    private ConfigManager configManager;
    private HookManager hookManager;
    private InstanceMonitor instanceMonitor;
    private IntegrationManager integrationManager;
    private JadedSyncPlayerManager jadedSyncPlayerManager;
    private Redis redis;

    @Override
    public void onEnable() {
        // Plugin startup logic
        JadedSyncAPI.initialize(this);

        this.integrationManager = new IntegrationManager();
        this.jadedSyncPlayerManager = new JadedSyncPlayerManager();

        configManager = new ConfigManager(this);
        hookManager = new HookManager(this);
        redis = new Redis(this);
        instanceMonitor = new InstanceMonitor(this);

        getServer().getPluginManager().registerEvents(new PlayerJoinListener(this), this);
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
        // Stop scheduled work before closing the Redis connection pool.
        if (instanceMonitor != null) {
            instanceMonitor.close();
        }

        if (redis != null) {
            try {
                if (instanceMonitor != null && redis.isSet()) {
                    final var current = instanceMonitor.getCurrentInstance();
                    redis.publish("jadedsync", RedisMessage.encode("server.unregister",
                            new Document("name", current.getName())
                                    .append("address", current.getAddress())
                                    .append("port", current.getPort())));
                    redis.del("jadedsync:servers:backend:" + current.getName());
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

    public JadedSyncPlayerManager getJadedSyncPlayerManager() {
        return this.jadedSyncPlayerManager;
    }

    public Redis getRedis() {
        return this.redis;
    }
}
