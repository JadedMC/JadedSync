/* This file is part of JadedSync, licensed under the MIT License. */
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

/** Represents a player being synced across the network. */
public class JadedSyncPlayer {
    private final JadedSyncBukkitPlugin plugin;
    private final UUID uuid;
    private final String name;
    private String skin = "";
    private final Map<String, String> integrations = new ConcurrentHashMap<>();
    private final long joinedTime;
    private volatile String server;
    private volatile String sessionToken;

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
        for (final ProfileProperty property : player.getPlayerProfile().getProperties()) {
            if (property.getName().equals("textures")) this.skin = property.getValue();
        }
        this.server = plugin.getInstanceMonitor().getCurrentInstance().getName();
        this.updateIntegrations();
    }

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
        this.joinedTime = document.get("joinedTime") instanceof Number value ? value.longValue() : 0L;
        this.server = document.getString("server");
        final Object stored = document.get("integrations");
        if (stored instanceof Document doc) {
            for (final String integration : doc.keySet()) {
                final Object value = doc.get(integration);
                if (!integration.isBlank() && value instanceof Document data) integrations.put(integration, data.toJson());
            }
        }
    }

    public void deleteIntegration(@NotNull final String integration) { integrations.remove(integration); }
    public String getIntegration(@NotNull final String integration) { return integrations.getOrDefault(integration, "{}"); }
    public long getJoinedTime() { return joinedTime; }
    public String getName() { return name; }
    public UUID getUniqueId() { return uuid; }

    public void syncData() {
        final String json = toJson();
        final String token = sessionToken;
        if (token == null) {
            plugin.getLogger().warning("Skipping player data sync for " + uuid + ": no session token is bound");
            return;
        }
        plugin.getPlayerPersistenceCoordinator().persist(uuid, token, json);
    }

    public String toJson() {
        final Document document = new Document().append("uuid", uuid.toString()).append("name", name)
                .append("skin", skin).append("joinedTime", joinedTime).append("server", server);
        final Document stored = new Document();
        for (final Map.Entry<String, String> entry : new HashMap<>(integrations).entrySet()) {
            final String json = entry.getValue();
            if (json != null && !json.isEmpty()) stored.append(entry.getKey(), Document.parse(json));
        }
        document.append("integrations", stored);
        return document.toJson();
    }

    public synchronized void bindSessionToken(@NotNull final String token) {
        if (token.isBlank()) throw new IllegalArgumentException("Session token must not be blank");
        sessionToken = token;
    }

    /** Returns the immutable proxy-issued token bound to this cached player session. */
    public String getSessionToken() { return sessionToken; }

    public String getServer() { return server; }
    public void setServer(@NotNull final String server) {
        final String normalized = Objects.requireNonNull(server, "Server name must not be null").trim();
        if (normalized.isEmpty()) throw new IllegalArgumentException("Server name must not be blank");
        this.server = normalized;
    }
    public String getSkin() { return skin; }
    public Player toPlayer() { return plugin.getServer().getPlayer(uuid); }

    public void updateIntegration(@NotNull final String integrationId) {
        final Integration integration = plugin.getIntegrationManager().getIntegration(integrationId);
        if (integration != null) integrations.put(integration.getId(), readIntegrationData(integration));
    }

    public void updateIntegrations() {
        for (final Integration integration : plugin.getIntegrationManager().getIntegrations()) {
            integrations.put(integration.getId(), readIntegrationData(integration));
        }
    }

    private String readIntegrationData(@NotNull final Integration integration) {
        final String id = integration.getId();
        final String json = Objects.requireNonNull(integration.getPlayerIntegration(this),
                "Integration '" + id + "' returned null player data");
        if (json.isBlank()) return "{}";
        try { Document.parse(json); }
        catch (RuntimeException exception) {
            throw new IllegalStateException("Integration '" + id + "' returned invalid player JSON", exception);
        }
        return json;
    }
}