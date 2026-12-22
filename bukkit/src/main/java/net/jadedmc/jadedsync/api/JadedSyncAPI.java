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
package net.jadedmc.jadedsync.api;

import net.jadedmc.jadedsync.JadedSyncBukkitPlugin;
import net.jadedmc.jadedsync.api.integration.Integration;
import net.jadedmc.jadedsync.api.player.JadedSyncPlayer;
import net.jadedmc.jadedsync.api.player.JadedSyncPlayerMap;
import net.jadedmc.jadedsync.api.server.CurrentInstance;
import net.jadedmc.jadedsync.api.server.ServerInstance;
import net.jadedmc.jadedsync.database.Redis;
import net.jadedmc.jadedsync.protocol.RedisMessage;
import org.bson.Document;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.*;
import java.util.concurrent.CompletableFuture;

public class JadedSyncAPI {
    private static JadedSyncBukkitPlugin plugin;

    /**
     * Initializes the API.
     * @param pl Instance of the PlayerPasswords plugin.
     */
    public static void initialize(@NotNull final JadedSyncBukkitPlugin pl) {
        plugin = pl;
    }

    /**
     * Get the current server instance.
     * @return Current instance.
     */
    public static CurrentInstance getCurrentInstance() {
        return plugin.getInstanceMonitor().getCurrentInstance();
    }

    public static Integration getIntegration(@NotNull final String id) {
        return plugin.getIntegrationManager().getIntegration(id);
    }

    public static Collection<Integration> getIntegrations() {
        return plugin.getIntegrationManager().getIntegrations();
    }

    /**
     *
     * @return
     */
    public static Redis getRedis() {
        return plugin.getRedis();
    }

    public static boolean hasIntegration(@NotNull final String integration) {
        return (plugin.getIntegrationManager().getIntegration(integration) != null);
    }

    /**
     * Gets the JadedSyncPlayer of a player with the given UUID.
     * <p><b>Warning: This is done on the thread this is called from. Should be used asynchronously.</b></p>
     * @param uuid UUID of the player to check.
     * @return JadedSyncPlayer object. Null if does not exist.
     */
    public static JadedSyncPlayer getPlayer(@NotNull final UUID uuid) {
        // Check if a local copy of the player exists first.
        final JadedSyncPlayer localPlayer = plugin.getJadedSyncPlayerManager().getPlayer(uuid);
        if(localPlayer != null) {
            return localPlayer;
        }

        // A single GET avoids the extra round trip and the race between EXISTS and GET.
        final Redis redis = plugin.getRedis();
        if (redis == null || !redis.isSet()) {
            return null;
        }

        final String json = redis.get("jadedsync:players:" + uuid);
        if (json == null || json.isBlank()) {
            return null;
        }

        try {
            return new JadedSyncPlayer(plugin, json);
        }
        catch (RuntimeException exception) {
            plugin.getLogger().warning("Unable to load cached player " + uuid + ": " + exception.getMessage());
            return null;
        }
    }

    public static JadedSyncPlayer getPlayer(@NotNull final String username) {
        final JadedSyncPlayerMap players = getPlayers();
        return players.get(username);
    }

    public static CompletableFuture<JadedSyncPlayer> getPlayerAsync(@NotNull final UUID uuid) {
        return CompletableFuture.supplyAsync(() -> getPlayer(uuid), plugin.getAsyncExecutor());
    }

    public static CompletableFuture<JadedSyncPlayer> getPlayerAsync(@NotNull final String username) {
        return CompletableFuture.supplyAsync(() -> getPlayer(username), plugin.getAsyncExecutor());
    }

    public static List<JadedSyncPlayer> getPlayers(@NotNull final Collection<UUID> uuids) {
        final List<JadedSyncPlayer> players = new ArrayList<>();

        for(final UUID uuid : uuids) {
            final JadedSyncPlayer player = getPlayer(uuid);

            // Skip the player if they do not exist.
            if(player == null) {
                continue;
            }

            players.add(player);
        }

        return players;
    }

    public static JadedSyncPlayerMap getPlayers() {
        final JadedSyncPlayerMap players = new JadedSyncPlayerMap();
        final Redis redis = plugin.getRedis();
        if (redis == null || !redis.isSet()) {
            return players;
        }

        // SCAN avoids the server-wide blocking behavior of Redis KEYS. Read values
        // in bounded MGET batches to avoid one network round trip per player.
        final List<String> keys = new ArrayList<>(redis.keys("jadedsync:players:*"));
        final int batchSize = 256;
        for (int offset = 0; offset < keys.size(); offset += batchSize) {
            final List<String> batch = keys.subList(offset, Math.min(offset + batchSize, keys.size()));
            for (final Map.Entry<String, String> entry : redis.getMany(batch).entrySet()) {
                final String json = entry.getValue();
                if (json.isBlank()) {
                    continue;
                }
                try {
                    players.add(new JadedSyncPlayer(plugin, json));
                }
                catch (RuntimeException exception) {
                    plugin.getLogger().warning("Skipping invalid cached player record " + entry.getKey() + ": "
                            + exception.getMessage());
                }
            }
        }
        return players;
    }

    public static CompletableFuture<List<JadedSyncPlayer>> getPlayersAsync(@NotNull final Collection<UUID> uuids) {
        return CompletableFuture.supplyAsync(() -> getPlayers(uuids), plugin.getAsyncExecutor());
    }

    public static CompletableFuture<JadedSyncPlayerMap> getPlayersAsync() {
        return CompletableFuture.supplyAsync(JadedSyncAPI::getPlayers, plugin.getAsyncExecutor());
    }

    /**
     * Check if a given player is already cached in Redis.
     * <p><b>Warning: This is done on the thread this is called from. Should be used asynchronously.</b></p>
     * @param uuid UUID of the player to check.
     * @return true if they are in Redis, false if they are not.
     */
    public static boolean hasPlayer(@NotNull final UUID uuid) {
        final Redis redis = plugin.getRedis();
        return redis != null && redis.isSet() && redis.exists("jadedsync:players:" + uuid);
    }

    public static CompletableFuture<Boolean> hasPlayerAsync(@NotNull final UUID uuid) {
        return CompletableFuture.supplyAsync(() -> hasPlayer(uuid), plugin.getAsyncExecutor());
    }

    public static void registerIntegration(@NotNull final Integration integration) {
        plugin.getIntegrationManager().registerIntegration(integration);
    }

    /**
     * Gets a collection of all currently cached server instances.
     * <p><b>Warning: This is done on the thread this is called from. Should be used asynchronously.</b></p>
     * @return All current server instances.
     */
    public static Collection<ServerInstance> getInstances() {
        return plugin.getInstanceMonitor().getInstances();
    }

    /**
     * Gets a collection of all currently cached server instances.
     * @return All current server instances.
     */
    public static CompletableFuture<Collection<ServerInstance>> getInstancesAsync() {
        return CompletableFuture.supplyAsync(JadedSyncAPI::getInstances, plugin.getAsyncExecutor());
    }

    /**
     * Get the current player count across all linked servers.
     * <p>Updated every 30 seconds.</p>
     * @return Current cached player count.
     */
    public static int getPlayerCount() {
        return plugin.getInstanceMonitor().getPlayerCount();
    }

    /**
     * Sends a chat message to a given player over the network, if they are online.
     * <p>You can use a comma to add multiple UUIDs.</p>
     * @param uuid UUID (as a String) of the player to send the chat message to.
     * @param message Chat message to be sent. Supports MiniMessage and Legacy.
     */
    public static void sendMessage(@NotNull final String uuid, @NotNull final String message) {
        final List<String> uuids = Arrays.stream(uuid.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .peek(UUID::fromString)
                .toList();
        if (uuids.isEmpty()) {
            return;
        }
        plugin.getRedis().publishAsync("jadedsync",
                RedisMessage.encode("player.message", new Document("uuids", uuids).append("message", message)));
    }

    /**
     * Sends a chat message to a given player over the network, if they are online.
     * @param uuid UUID of the player to send the chat message to.
     * @param message Chat message to be sent. Supports MiniMessage and Legacy.
     */
    public static void sendMessage(@NotNull final UUID uuid, @NotNull final String message) {
        sendMessage(uuid.toString(), message);
    }

    /**
     * Sends a chat message to a given player over the network, if they are online.
     * @param jadedSyncPlayer JadedSyncPlayer to send the chat message to.
     * @param message Chat message to be sent. Supports MiniMessage and Legacy.
     */
    public static void sendMessage(@NotNull final JadedSyncPlayer jadedSyncPlayer, @NotNull final String message) {
        sendMessage(jadedSyncPlayer.getUniqueId(), message);
    }

    /**
     * Sends a chat message to a given player over the network, if they are online.
     * @param offlinePlayer OfflinePlayer to send the chat message to.
     * @param message Chat message to be sent. Supports MiniMessage and Legacy.
     */
    public static void sendMessage(@NotNull final OfflinePlayer offlinePlayer, @NotNull final String message) {
        sendMessage(offlinePlayer.getUniqueId(), message);
    }

    /**
     * Sends a chat message to a group of players over the network, if they are online.
     * @param uuids UUIDs of the players to send the chat message to.
     * @param message Chat message to be sent. Supports MiniMessage and Legacy.
     */
    public static void sendMessage(@NotNull final Collection<UUID> uuids, @NotNull final String message) {
        if (uuids.isEmpty()) {
            return;
        }
        sendMessage(String.join(",", uuids.stream().map(UUID::toString).toList()), message);
    }

    /**
     * Sends the given player to the given server, from anywhere in the network.
     * @param uuid UUID of the player to change server of.
     * @param serverName Name of the server to change to.
     */
    public static void sendToServer(@NotNull final String uuid, @NotNull final String serverName) {
        final List<String> uuids = Arrays.stream(uuid.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .peek(UUID::fromString)
                .toList();
        if (uuids.isEmpty() || serverName.isBlank()) {
            return;
        }
        plugin.getRedis().publishAsync("jadedsync",
                RedisMessage.encode("player.connect", new Document("uuids", uuids).append("server", serverName)));
    }

    /**
     * Sends the given player to the given server, from anywhere in the network.
     * @param uuid UUID of the player to change server of.
     * @param serverInstance Server to change to.
     */
    public static void sendToServer(@NotNull final String uuid, @NotNull final ServerInstance serverInstance) {
        sendToServer(uuid, serverInstance.getName());
    }

    /**
     * Sends the given player to the given server, from anywhere in the network.
     * @param uuid UUID of the player to change server of.
     * @param serverName Name of the server to change to.
     */
    public static void sendToServer(@NotNull final UUID uuid, @NotNull final String serverName) {
        sendToServer(uuid.toString(), serverName);
    }

    /**
     * Sends the given player to the given server, from anywhere in the network.
     * @param uuid UUID of the player to change server of.
     * @param serverInstance Server to change to.
     */
    public static void sendToServer(@NotNull final UUID uuid, @NotNull final ServerInstance serverInstance) {
        sendToServer(uuid.toString(), serverInstance);
    }

    /**
     * Sends the given player to the given server, from anywhere in the network.
     * @param jadedSyncPlayer Player to change server of.
     * @param serverName Name of the server to change to.
     */
    public static void sendToServer(@NotNull final JadedSyncPlayer jadedSyncPlayer, @NotNull final String serverName) {
        sendToServer(jadedSyncPlayer.getUniqueId(), serverName);
    }

    /**
     * Sends the given player to the given server, from anywhere in the network.
     * @param jadedSyncPlayer Player to change server of.
     * @param serverInstance Server to change to.
     */
    public static void sendToServer(@NotNull final JadedSyncPlayer jadedSyncPlayer, @NotNull final ServerInstance serverInstance) {
        sendToServer(jadedSyncPlayer.getUniqueId(), serverInstance);
    }

    /**
     * Sends the given player to the given server, from anywhere in the network.
     * @param offlinePlayer Player to change server of.
     * @param serverName Name of the server to change to.
     */
    public static void sendToServer(@NotNull final OfflinePlayer offlinePlayer, @NotNull final String serverName) {
        sendToServer(offlinePlayer.getUniqueId(), serverName);
    }

    /**
     * Sends the given player to the given server, from anywhere in the network.
     * @param offlinePlayer Player to change server of.
     * @param serverInstance Server to change to.
     */
    public static void sendToServer(@NotNull final OfflinePlayer offlinePlayer, @NotNull final ServerInstance serverInstance) {
        sendToServer(offlinePlayer.getUniqueId(), serverInstance);
    }

    /**
     * Sends a given player to the current server.
     * @param uuid UUID of the player to summon.
     */
    public static void summonPlayer(@NotNull final String uuid) {
        sendToServer(uuid, plugin.getInstanceMonitor().getCurrentInstance().getName());
    }

    /**
     * Sends a player to the current server.
     * @param uuid UUID of the player to summon.
     */
    public static void summonPlayer(@NotNull final UUID uuid) {
        summonPlayer(uuid.toString());
    }

    /**
     * Sends a player to the current server.
     * @param offlinePlayer Player to summon.
     */
    public static void summonPlayer(@NotNull final OfflinePlayer offlinePlayer) {
        summonPlayer(offlinePlayer.getUniqueId());
    }

    /**
     * Sends a group of players to the current server.
     * @param uuids UUIDs of the players to summon.
     */
    public static void summonPlayers(@NotNull final Collection<UUID> uuids) {
        uuids.forEach(JadedSyncAPI::summonPlayer);
    }

    /**
     * Updates the stored integrations of a player. Useful when reading new saved data.
     * @param player Player to update integrations of.
     */
    public static void updatePlayerIntegrations(@NotNull final Player player) {
        final JadedSyncPlayer jadedSyncPlayer = getPlayer(player.getUniqueId());

        if(jadedSyncPlayer == null) {
            return;
        }

        jadedSyncPlayer.updateIntegrations();
        jadedSyncPlayer.syncData();
    }
}