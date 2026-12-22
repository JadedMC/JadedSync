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

import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.Player;
import dev.dejvokep.boostedyaml.YamlDocument;
import dev.dejvokep.boostedyaml.dvs.versioning.BasicVersioning;
import dev.dejvokep.boostedyaml.settings.dumper.DumperSettings;
import dev.dejvokep.boostedyaml.settings.general.GeneralSettings;
import dev.dejvokep.boostedyaml.settings.loader.LoaderSettings;
import dev.dejvokep.boostedyaml.settings.updater.UpdaterSettings;
import net.jadedmc.jadedsync.database.Redis;
import net.jadedmc.jadedsync.listeners.DisconnectListener;
import net.jadedmc.jadedsync.listeners.ServerConnectedListener;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.bstats.velocity.Metrics;
import org.slf4j.Logger;

import javax.inject.Inject;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

@Plugin(
        id = "jadedsync",
        name = "JadedSync",
        version = "${project.version}",
        url = "https://www.jadedmc.net",
        authors = {"JadedMC"}
)
public class JadedSyncVelocityPlugin {
    private final Redis redis;
    private YamlDocument config;
    private final Logger logger;
    private final ProxyServer proxyServer;
    private final Metrics.Factory metricsFactory;
    private final ConcurrentMap<UUID, PlayerSessionRef> playerSessions = new ConcurrentHashMap<>();

    @Inject
    public JadedSyncVelocityPlugin(final ProxyServer proxyServer, final Logger logger, @DataDirectory Path dataDirectory, Metrics.Factory metricsFactory) {
        this.proxyServer = proxyServer;
        this.logger = logger;
        this.metricsFactory = metricsFactory;

        // Load the configuration file.
        try {
            config = YamlDocument.create(new File(dataDirectory.toFile(), "config.yml"), Objects.requireNonNull(getClass().getResourceAsStream("/config.yml"), "Missing config.yml"));

            /*
            config = YamlDocument.create(new File(dataDirectory.toFile(), "config.yml"),
                    Objects.requireNonNull(getClass().getResourceAsStream("/config.yml")),
                    GeneralSettings.DEFAULT,
                    LoaderSettings.builder().setAutoUpdate(true).build(),
                    DumperSettings.DEFAULT,
                    UpdaterSettings.builder().setVersioning(new BasicVersioning("file-version")).setOptionSorting(UpdaterSettings.OptionSorting.SORT_BY_DEFAULTS).build());
            config.update();
            config.save();

             */
        }
        catch(IOException exception) {
            throw new IllegalStateException("Unable to load JadedSync Velocity configuration.", exception);
        }

        // Connect to redis.
        redis = new Redis(this);

    }

    @Subscribe
    public void onProxyInitialization(ProxyInitializeEvent event) {
        // Register events.
        proxyServer.getEventManager().register(this, new ServerConnectedListener(this));
        proxyServer.getEventManager().register(this, new DisconnectListener(this));

        // Enable bStats
        metricsFactory.make(this, 26851);
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        redis.close();
    }

    public Logger getLogger() {
        return logger;
    }

    public YamlDocument getConfig() {
        return config;
    }

    public ProxyServer getProxyServer() {
        return proxyServer;
    }

    public Redis getRedis() {
        return redis;
    }

    /** Stores the latest proxy-issued token for a player's active backend session. */
    public void setPlayerSession(final Player player, final String token) {
        playerSessions.put(player.getUniqueId(), new PlayerSessionRef(player, token));
    }

    /** Removes the token only when this exact proxy player session is still current. */
    public String removePlayerSession(final Player player) {
        final UUID playerId = player.getUniqueId();
        final PlayerSessionRef session = playerSessions.get(playerId);
        if (session == null || session.player() != player) {
            return null;
        }
        return playerSessions.remove(playerId, session) ? session.token() : null;
    }

    private record PlayerSessionRef(Player player, String token) {
    }
}
