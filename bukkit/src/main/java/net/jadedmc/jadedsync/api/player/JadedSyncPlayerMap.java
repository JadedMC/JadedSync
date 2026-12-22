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
import java.util.HashMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class JadedSyncPlayerMap {
    private final ConcurrentHashMap<UUID, JadedSyncPlayer> playersByUUID = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, JadedSyncPlayer> playersByName = new ConcurrentHashMap<>();

    public void add(@NotNull final JadedSyncPlayer player) {
        this.playersByUUID.put(player.getUniqueId(), player);
        this.playersByName.put(player.getName(), player);
    }

    /**
     * Check if the map contains a player with a given username.
     * @param username Username to check.
     * @return true if the player is contained, false if they are not.
     */
    public boolean contains(@NotNull final String username) {
        return playersByName.contains(username);
    }

    /**
     * Check if the map contains a player with a given uuid.
     * @param uuid UUID to check.
     * @return true if the player is contained, false if they are not.
     */
    public boolean contains(@NotNull final UUID uuid) {
        return playersByUUID.contains(uuid);
    }

    /**
     * Check if the map contains a player with a given Bukkit Player.
     * @param player Player to check.
     * @return true if the player is contained, false if they are not.
     */
    public boolean contains(@NotNull final OfflinePlayer player) {
        return contains(player.getUniqueId());
    }

    /**
     * Get a player from their username.
     * @param username Username of the player to get.
     * @return The associated player, null if not found.
     */
    public JadedSyncPlayer get(@NotNull final String username) {
        for(final JadedSyncPlayer syncPlayer : this.playersByName.values()) {
            if(syncPlayer.getName().equalsIgnoreCase(username)) {
                return syncPlayer;
            }
        }

        return null;
    }

    public JadedSyncPlayer get(@NotNull final UUID uuid) {
        for(final JadedSyncPlayer syncPlayer : this.playersByUUID.values()) {
            if(syncPlayer.getUniqueId().equals(uuid)) {
                return syncPlayer;
            }
        }

        return null;
    }

    public void remove(@NotNull final JadedSyncPlayer player) {
        this.playersByUUID.remove(player.getUniqueId());
        this.playersByName.remove(player.getName());
    }

    public void remove(@NotNull final UUID uuid) {
        final JadedSyncPlayer player = get(uuid);

        if(player == null) {return;}
        this.playersByUUID.remove(player.getUniqueId());
        this.playersByName.remove(player.getName());
    }

    public Collection<JadedSyncPlayer> getPlayers() {
        return this.playersByUUID.values();
    }
}