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

import com.destroystokyo.paper.profile.ProfileProperty;
import net.jadedmc.jadedsync.JadedSyncBukkitPlugin;
import net.jadedmc.jadedsync.api.integration.Integration;
import org.bson.Document;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Objects;
import java.util.UUID;

/**
 * Represents a player being synced across the network.
 * Data is stored in Redis
 */
public class JadedSyncPlayer {
    private final JadedSyncBukkitPlugin plugin;
    private final UUID uuid;
    private final String name;
    private String skin = "";
    private final Map<String, String> integrations = new ConcurrentHashMap<>();
    private final long joinedTime;
    private volatile String server;
    // Immutable for this player object's lifetime; never adopt a later backend token.
    private volatile String sessionToken;
    /**
     * Creates a JadedSyncPlayer from a Bukkit Player object.
     * Used when creating a new player not already saved to Redis.
     * @param plugin Instance of the plugin.
     * @param player Player to save.
     */
    public JadedSyncPlayer(@NotNull final JadedSyncBukkitPlugin plugin, @NotNull final Player player) {
        this(plugin, player, null);
    }

    public JadedSyncPlayer(@NotNull final JadedSyncBukkitPlugin plugin, @NotNull final Player player,
                           final String sessionToken) {
        this.plugin = plugin;
        this.sessionToken = sessionToken;
        this.uuid = player.getUniqueId();
        this.name = player.getName();
        this.joinedTime = System.currentTimeMillis();

        for(final ProfileProperty property : player.getPlayerProfile().getProperties()) {
            if(!property.getName().equals("textures")) {
                continue;
            }

            this.skin = property.getValue();
        }

        this.server = plugin.getInstanceMonitor().getCurrentInstance().getName();

        this.updateIntegrations();
    }

    /**
     * Creates a JadedSyncPlayer from given Json data.
     * Used when loading a player from Redis.
     * @param plugin Instance of the plugin.
     * @param json Json data that makes up the player.
     */
    public JadedSyncPlayer(@NotNull final JadedSyncBukkitPlugin plugin, @NotNull final String json) {
        this(plugin, json, null);
    }

    public JadedSyncPlayer(@NotNull final JadedSyncBukkitPlugin plugin, @NotNull final String json,
                           final String sessionToken) {
        this.plugin = plugin;
        this.sessionToken = sessionToken;
        final Document document = Document.parse(json);

        this.uuid = UUID.fromString(Objects.requireNonNull(document.getString("uuid"), "Player UUID is missing"));
        this.name = Objects.requireNonNull(document.getString("name"), "Player name is missing");
        this.skin = Objects.requireNonNullElse(document.getString("skin"), "");
        this.joinedTime = document.get("joinedTime") instanceof Number joinedTime
                ? joinedTime.longValue() : 0L;
        this.server = document.getString("server");

        // Integration data was added after the initial player record format. Older
        // records may legitimately omit it, so treat the field as an empty object.
        final Object integrationsValue = document.get("integrations");
        final Document integrationsDocument = integrationsValue instanceof Document value ? value : null;
        if (integrationsDocument != null) {
            for (final String integration : integrationsDocument.keySet()) {
                final Object integrationValue = integrationsDocument.get(integration);
                if (!integration.isBlank() && integrationValue instanceof Document integrationDocument) {
                    this.integrations.put(integration, integrationDocument.toJson());
                }
            }
        }
    }

    /**
     * Deletes saved data from a specific integration.
     * @param integration ID of the integration to delete.
     */
    public void deleteIntegration(@NotNull final String integration) {
        this.integrations.remove(integration);
    }

    /**
     * Gets the Json data being cached by a given integration.
     * @param integration Integration to get the data of.
     * @return Json data.
     */
    public String getIntegration(@NotNull final String integration) {
        return this.integrations.getOrDefault(integration, "{}");
    }

    /**
     * Get the time (in ms since epoch) that the player joined the network.
     * @return Time the player joined.
     */
    public long getJoinedTime() {
        return this.joinedTime;
    }

    /**
     * Get the player's username.
     * @return Username of the player.
     */
    public String getName() {
        return this.name;
    }

    /**
     * Get the player's UUID.
     * @return UUID.
     */
    public UUID getUniqueId() {
        return this.uuid;
    }

    /**
     * Syncs the player's data to Redis.
     */
    public void syncData() {
        // Serialize on the calling thread so later mutations cannot change the
        // snapshot while it waits in the bounded asynchronous persistence queue.
        final String json = this.toJson();
        final String token = this.sessionToken;
        if (token == null) {
            plugin.getLogger().warning("Skipping player data sync for " + this.uuid + ": no session token is bound");
            return;
        }
        plugin.getPlayerPersistenceCoordinator().persist(this.uuid, token, json);
    }

    /**
     * Get the Json representation of the player.
     * @return Json representing the player.
     */
    public String toJson() {
        final Document document = new Document()
                .append("uuid", this.uuid.toString())
                .append("name", this.name)
                .append("skin", this.skin)
                .append("joinedTime", this.joinedTime)
                .append("server", this.server);

        final Document integrationsDocument = new Document();

        // Get data saved from the integration.
        for(final Map.Entry<String, String> entry : new HashMap<>(this.integrations).entrySet()) {
            final String integration = entry.getKey();
            final String json = entry.getValue();

            // Skip integrations that are empty.
            if(json == null || json.isEmpty()) {
                continue;
            }

            final Document integrationDocument = Document.parse(json);
            integrationsDocument.append(integration, integrationDocument);
        }

        document.append("integrations", integrationsDocument);

        // Convert Bson to Json.
        return document.toJson();
    }

    /**
     * Updates the token after a validated proxy notification for this backend.
     * Queued writes retain the token captured when they were submitted, so a
     * previous session's pending write cannot inherit this newer token.
     */
    public synchronized void bindSessionToken(@NotNull final String token) {
        if (token.isBlank()) throw new IllegalArgumentException("Session token must not be blank");
        sessionToken = token;
    }

    /**
     * Get the name of the server the player is currently on.
     * @return Server name.
     */
    public String getServer() {
        return this.server;
    }

    /**
     * Updates the server currently associated with this player record.
     * @param server Name of the server the player is now connected to.
     */
    public void setServer(@NotNull final String server) {
        final String normalized = Objects.requireNonNull(server, "Server name must not be null").trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Server name must not be blank");
        }
        this.server = normalized;
    }

    /**
     * Get the base64 encoding of the player's skin.
     * Useful for displaying player heads cross-server.
     * @return Base64 skin encoding.
     */
    public String getSkin() {
        return this.skin;
    }

    /**
     * Gets the Player object being represented.
     * @return Bukkit Player being cached, null if not online.
     */
    public Player toPlayer() {
        return plugin.getServer().getPlayer(this.uuid);
    }

    /**
     * Updates the cached data for a specific integration.
     * Must be called on the Paper primary thread because integration callbacks may
     * access Bukkit APIs.
     * @param integration ID of the integration to update.
     */
    public void updateIntegration(@NotNull final String integrationId) {
        final Integration integration = plugin.getIntegrationManager().getIntegration(integrationId);
        if (integration == null) {
            return;
        }

        this.integrations.put(integration.getId(), readIntegrationData(integration));
    }

    /**
     * Updates the cached data for all integrations.
     * Must be called on the Paper primary thread because integration callbacks may
     * access Bukkit APIs.
     */
    public void updateIntegrations() {
        for (final Integration integration : plugin.getIntegrationManager().getIntegrations()) {
            final String integrationId = integration.getId();
            this.integrations.put(integrationId, readIntegrationData(integration));
        }
    }

    /**
     * Reads and validates an integration's JSON object before it enters player state.
     * Invalid integration data must not fail later during serialization on an async
     * persistence worker, where the originating integration call would be obscured.
     */
    private String readIntegrationData(@NotNull final Integration integration) {
        final String integrationId = integration.getId();
        final String json = Objects.requireNonNull(integration.getPlayerIntegration(this),
                "Integration '" + integrationId + "' returned null player data");

        if (json.isBlank()) {
            return "{}";
        }

        try {
            Document.parse(json);
        }
        catch (RuntimeException exception) {
            throw new IllegalStateException("Integration '" + integrationId
                    + "' returned invalid player JSON", exception);
        }

        return json;
    }
}