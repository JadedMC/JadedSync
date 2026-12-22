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
package net.jadedmc.jadedsync.api.player;

import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class JadedSyncPlayerMap {
    private final ConcurrentHashMap<UUID, JadedSyncPlayer> playersByUUID = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, JadedSyncPlayer> playersByName = new ConcurrentHashMap<>();

    public synchronized void add(@NotNull final JadedSyncPlayer player) {
        final UUID uuid = player.getUniqueId();
        final String name = normalize(player.getName());
        final JadedSyncPlayer previous = playersByUUID.put(uuid, player);

        // A player may have changed their username since the previous insertion.
        if (previous != null) {
            playersByName.remove(normalize(previous.getName()), previous);
        }

        // A normalized username can only identify one cached player. If a stale
        // record with a different UUID claims the same name, evict it from both
        // indexes so UUID and name lookups cannot disagree.
        final JadedSyncPlayer nameCollision = playersByName.put(name, player);
        if (nameCollision != null && !uuid.equals(nameCollision.getUniqueId())) {
            playersByUUID.remove(nameCollision.getUniqueId(), nameCollision);
        }
    }

    /**
     * Check if the map contains a player with a given username.
     * @param username Username to check.
     * @return true if the player is contained, false if they are not.
     */
    public synchronized boolean contains(@NotNull final String username) {
        return playersByName.containsKey(normalize(username));
    }

    /**
     * Check if the map contains a player with a given uuid.
     * @param uuid UUID to check.
     * @return true if the player is contained, false if they are not.
     */
    public synchronized boolean contains(@NotNull final UUID uuid) {
        return playersByUUID.containsKey(uuid);
    }

    /**
     * Check if the map contains a player with a given Bukkit Player.
     * @param player Player to check.
     * @return true if the player is contained, false if they are not.
     */
    public synchronized boolean contains(@NotNull final OfflinePlayer player) {
        return contains(player.getUniqueId());
    }

    /**
     * Get a player from their username.
     * @param username Username of the player to get.
     * @return The associated player, null if not found.
     */
    public synchronized JadedSyncPlayer get(@NotNull final String username) {
        return playersByName.get(normalize(username));
    }

    public synchronized JadedSyncPlayer get(@NotNull final UUID uuid) {
        return playersByUUID.get(uuid);
    }

    public synchronized void remove(@NotNull final JadedSyncPlayer player) {
        playersByUUID.remove(player.getUniqueId(), player);
        playersByName.remove(normalize(player.getName()), player);
    }

    public synchronized void remove(@NotNull final UUID uuid) {
        final JadedSyncPlayer player = playersByUUID.remove(uuid);

        if (player == null) {
            return;
        }

        playersByName.remove(normalize(player.getName()), player);
    }

    /**
     * Get a snapshot of all players currently in the map.
     * @return An immutable collection of players.
     */
    public synchronized Collection<JadedSyncPlayer> getPlayers() {
        return List.copyOf(playersByUUID.values());
    }

    private String normalize(@NotNull final String username) {
        return username.toLowerCase(Locale.ROOT);
    }
}
