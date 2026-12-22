/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.platform.paper;

import net.jadedmc.jadedsync.JadedSyncBukkitPlugin;
import net.jadedmc.jadedsync.api.*;
import net.jadedmc.jadedsync.api.player.JadedSyncPlayer;
import net.jadedmc.jadedsync.api.server.CurrentInstance;
import net.jadedmc.jadedsync.api.server.ServerInstance;
import net.jadedmc.jadedsync.database.Redis;
import net.jadedmc.jadedsync.protocol.RedisMessage;
import net.jadedmc.jadedsync.protocol.RecipientIds;
import net.jadedmc.jadedsync.integration.IntegrationRegistry;
import net.jadedmc.jadedsync.api.integration.IntegrationService;
import net.jadedmc.jadedsync.api.integration.IntegrationDataService;
import net.jadedmc.jadedsync.api.integration.NetworkIntegration;
import net.jadedmc.jadedsync.platform.paper.integration.PaperIntegration;
import org.bukkit.entity.Player;
import org.bson.Document;

import java.util.*;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * Paper implementation of the platform-neutral JadedSync service contract.
 * Redis I/O is always submitted to the plugin-owned bounded executor.
 */
public final class PaperJadedSync implements JadedSync {
    private static final String PLAYER_PREFIX = "jadedsync:players:";
    private static final String SERVER_PREFIX = "jadedsync:servers:backend:";
    private static final int BATCH_SIZE = 256;

    private final JadedSyncBukkitPlugin plugin;
    private final PlayerService players = new PaperPlayers();
    private final ServerService servers = new PaperServers();
    private final MessagingService messaging = new PaperMessaging();
    private final IntegrationDataService integrationData;
    private final IntegrationRegistry integrations = new IntegrationRegistry(message -> submit(() -> {
        redis().publishRequired("jadedsync", RedisMessage.encode("integration.message",
                new Document("integration", message.integrationId()).append("message", message.message())));
        return null;
    }), message -> plugin.getLogger().warning(message));

    public PaperJadedSync(final JadedSyncBukkitPlugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.integrationData = new PaperIntegrationData();
    }

    @Override public PlayerService players() { return players; }
    @Override public ServerService servers() { return servers; }
    @Override public MessagingService messaging() { return messaging; }
    @Override public IntegrationService integrations() { return integrations; }
    @Override public IntegrationDataService integrationData() { return integrationData; }

    /** Runs registered Paper integration hooks after the player has been loaded. */
    public void onPlayerJoin(final Player player) {
        refreshPaperPlayerIntegrations(player, true);
    }

    /** Runs registered Paper integration hooks before the final player snapshot is queued. */
    public void onPlayerQuit(final Player player) {
        refreshPaperPlayerIntegrations(player, false);
    }

    private void refreshPaperPlayerIntegrations(final Player player, final boolean joining) {
        if (!org.bukkit.Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Paper integration hooks must run on the primary thread");
        }
        for (final NetworkIntegration integration : integrations.all()) {
            if (!(integration instanceof PaperIntegration paperIntegration)) continue;
            try {
                if (joining) paperIntegration.onPlayerJoin(player);
                else paperIntegration.onPlayerQuit(player);
                final String json = paperIntegration.collectPlayerData(player);
                if (json != null && !json.isBlank()) {
                    integrationData.setPlayerData(player.getUniqueId(), integration.id(), json)
                            .exceptionally(failure -> {
                                plugin.getLogger().warning("Unable to store player integration data for '"
                                        + integration.id() + "': " + failure.getMessage());
                                return false;
                            });
                }
            }
            catch (RuntimeException exception) {
                plugin.getLogger().warning("Paper integration '" + integration.id()
                        + "' failed during player lifecycle: " + exception.getMessage());
            }
        }
    }

    /** Refreshes platform-specific server data during the Paper heartbeat. */
    public void refreshServerIntegrations(final CurrentInstance currentInstance) {
        if (!org.bukkit.Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Paper server integration hooks must run on the primary thread");
        }
        for (final NetworkIntegration integration : integrations.all()) {
            if (!(integration instanceof PaperIntegration paperIntegration)) continue;
            try {
                paperIntegration.onServerHeartbeat(currentInstance);
                final String json = paperIntegration.collectServerData(currentInstance);
                if (json != null && !json.isBlank()) {
                    integrationData.setServerData(currentInstance.getName(), integration.id(), json)
                            .exceptionally(failure -> {
                                plugin.getLogger().warning("Unable to store server integration data for '"
                                        + integration.id() + "': " + failure.getMessage());
                                return null;
                            });
                }
            }
            catch (RuntimeException exception) {
                plugin.getLogger().warning("Paper integration '" + integration.id()
                        + "' failed during server heartbeat: " + exception.getMessage());
            }
        }
    }

    /** Delivers a Redis integration message on Paper's primary thread. */
    public void dispatchIntegrationMessage(final String integrationId, final String message) {
        integrations.dispatchMessage(integrationId, message);
    }

    private <T> CompletionStage<T> submit(final Supplier<T> operation) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                if (!plugin.isEnabled()) {
                    throw new IllegalStateException("JadedSync is not enabled");
                }
                return operation.get();
            }, plugin.getAsyncExecutor());
        }
        catch (java.util.concurrent.RejectedExecutionException exception) {
            return CompletableFuture.failedFuture(exception);
        }
    }

    private Redis redis() {
        final Redis redis = plugin.getRedis();
        if (redis == null || !redis.isSet()) {
            throw new IllegalStateException("Redis is not configured");
        }
        if (redis.isClosed()) {
            throw new IllegalStateException("Redis is not available");
        }
        return redis;
    }

    private static long longValue(final Object value, final long fallback) {
        if (!(value instanceof Number number)) return fallback;
        if (number instanceof Double || number instanceof Float) {
            final double numeric = number.doubleValue();
            if (!Double.isFinite(numeric) || numeric < Long.MIN_VALUE || numeric >= 0x1.0p63) {
                return fallback;
            }
        }
        return number.longValue();
    }

    private PlayerSnapshot snapshot(final String json) {
        final Document document = Document.parse(json);
        final Object integrationsValue = document.get("integrations");
        final Document integrations = integrationsValue instanceof Document value ? value : null;
        final Map<String, String> integrationData = new HashMap<>();
        if (integrations != null) {
            integrations.forEach((key, value) -> {
                if (!key.isBlank() && value instanceof Document data) integrationData.put(key, data.toJson());
            });
        }
        return new PlayerSnapshot(
                UUID.fromString(Objects.requireNonNull(document.getString("uuid"), "Player UUID missing")),
                Objects.requireNonNull(document.getString("name"), "Player name missing"),
                document.getString("skin"),
                Instant.ofEpochMilli(longValue(document.get("joinedTime"), 0L)),
                document.getString("server"),
                mergeIntegrationData(integrationData, redis().getPlayerIntegrationData(
                        UUID.fromString(Objects.requireNonNull(document.getString("uuid"), "Player UUID missing")))));
    }

    private ServerSnapshot serverSnapshot(final String json) {
        final Document document = Document.parse(json);
        // ServerInstance supplies legacy defaults for older callers. The shared API
        // must reject incomplete records just as the Velocity adapter does.
        Objects.requireNonNull(document.getString("serverName"), "Server name missing");
        Objects.requireNonNull(document.getString("address"), "Server address missing");
        return snapshot(new ServerInstance(document));
    }

    private ServerSnapshot snapshot(final ServerInstance instance) {
        return new ServerSnapshot(instance.getName(), instance.getAddress(), instance.getPort(),
                ServerStatus.from(instance.getStatus().name()), instance.getCapacity(), instance.getOnline(),
                Instant.ofEpochMilli(instance.getStartTime()), Instant.ofEpochMilli(instance.getLastHeartbeat()), instance.getVersion(),
                instance.getPlayers(), List.copyOf(instance.getTags()), mergeIntegrationData(
                        instance.getIntegrations(), redis().getServerIntegrationData(instance.getName())));
    }

    private static Map<String, String> mergeIntegrationData(final Map<String, String> legacy, final Map<String, String> atomic) {
        final Map<String, String> merged = new HashMap<>(legacy);
        merged.putAll(atomic);
        return Map.copyOf(merged);
    }

    private final class PaperIntegrationData implements IntegrationDataService {
        @Override public CompletionStage<Boolean> setPlayerData(UUID playerId, String integrationId, String json) {
            Objects.requireNonNull(playerId, "playerId");
            final String id = validateIntegrationId(integrationId), value = validateJsonObject(json);
            final JadedSyncPlayer player = plugin.getJadedSyncPlayerManager().getPlayer(playerId);
            final String token = player == null ? null : player.getSessionToken();
            return submit(() -> token != null && redis().setPlayerIntegrationDataIfSession(playerId, token, id, value));
        }
        @Override public CompletionStage<Boolean> removePlayerData(UUID playerId, String integrationId) {
            Objects.requireNonNull(playerId, "playerId");
            final String id = validateIntegrationId(integrationId);
            final JadedSyncPlayer player = plugin.getJadedSyncPlayerManager().getPlayer(playerId);
            final String token = player == null ? null : player.getSessionToken();
            return submit(() -> token != null && redis().deletePlayerIntegrationDataIfSession(playerId, token, id));
        }
        @Override public CompletionStage<Void> setServerData(String serverName, String integrationId, String json) {
            final String server = validateServerName(serverName), id = validateIntegrationId(integrationId);
            final String value = validateJsonObject(json);
            return submit(() -> { redis().setServerIntegrationData(server, id, value); return null; });
        }
        @Override public CompletionStage<Void> removeServerData(String serverName, String integrationId) {
            final String server = validateServerName(serverName), id = validateIntegrationId(integrationId);
            return submit(() -> { redis().deleteServerIntegrationData(server, id); return null; });
        }
    }
    private static String validateIntegrationId(String id) {
        if (id == null || !id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")) throw new IllegalArgumentException("Invalid integration ID");
        return id;
    }
    private static String validateServerName(String name) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("serverName must not be blank");
        return name.trim();
    }
    private static String validateJsonObject(String json) {
        if (json == null || json.isBlank()) throw new IllegalArgumentException("Integration JSON must not be blank");
        Document.parse(json);
        return json;
    }

    private final class PaperPlayers implements PlayerService {
        @Override
        public CompletionStage<Optional<PlayerSnapshot>> find(final UUID playerId) {
            Objects.requireNonNull(playerId, "playerId");
            return submit(() -> Optional.ofNullable(redis().get(PLAYER_PREFIX + playerId))
                    .filter(value -> !value.isBlank()).map(PaperJadedSync.this::snapshot));
        }

        @Override
        public CompletionStage<Optional<PlayerSnapshot>> findByName(final String name) {
            if (name == null || name.isBlank()) return CompletableFuture.failedFuture(
                    new IllegalArgumentException("name must not be blank"));
            return submit(() -> {
                final PlayerSnapshot[] match = new PlayerSnapshot[1];
                redis().forEachMatchingValue(PLAYER_PREFIX + "*", (key, json) -> {
                    try {
                        final PlayerSnapshot player = snapshot(json);
                        if (player.name().equalsIgnoreCase(name.trim())) {
                            match[0] = player;
                            return false;
                        }
                    }
                    catch (RuntimeException exception) {
                        plugin.getLogger().warning("Ignoring invalid player snapshot: " + exception.getMessage());
                    }
                    return true;
                });
                return Optional.ofNullable(match[0]);
            });
        }

        @Override
        public CompletionStage<List<PlayerSnapshot>> findAll(final Collection<UUID> playerIds) {
            final List<UUID> ids = List.copyOf(new LinkedHashSet<>(
                    Objects.requireNonNull(playerIds, "playerIds")));
            return submit(() -> {
                final Redis redis = redis();
                final List<PlayerSnapshot> result = new ArrayList<>();
                for (int offset = 0; offset < ids.size(); offset += BATCH_SIZE) {
                    final List<UUID> batch = ids.subList(offset, Math.min(offset + BATCH_SIZE, ids.size()));
                    final List<String> keys = batch.stream().map(id -> PLAYER_PREFIX + id).toList();
                    final Map<String, String> values = redis.getMany(keys);
                    for (String key : keys) {
                        final String json = values.get(key);
                        if (json == null || json.isBlank()) continue;
                        try { result.add(snapshot(json)); }
                        catch (RuntimeException exception) {
                            plugin.getLogger().warning("Ignoring invalid player snapshot: " + exception.getMessage());
                        }
                    }
                }
                return List.copyOf(result);
            });
        }
    }

    private final class PaperServers implements ServerService {
        /**
         * Reads live Paper server state. Bukkit requires these live player and
         * capacity reads to occur on the primary server thread.
         */
        @Override
        public Optional<ServerSnapshot> current() {
            if (!org.bukkit.Bukkit.isPrimaryThread()) {
                throw new IllegalStateException("servers().current() must be called on the Paper primary thread");
            }
            final CurrentInstance current = plugin.getInstanceMonitor().getCurrentInstance();
            final Map<String, String> integrations = new HashMap<>();
            plugin.getIntegrationManager().getIntegrations().forEach(integration -> {
                final String data = current.getIntegration(integration.getId());
                if (data != null && !data.isBlank()) integrations.put(integration.getId(), data);
            });
            final List<UUID> onlinePlayers = org.bukkit.Bukkit.getOnlinePlayers().stream()
                    .map(org.bukkit.entity.Player::getUniqueId).toList();
            final int capacity = current.getCapacity();
            final int online = onlinePlayers.size();
            final String status = capacity > 0 && online >= capacity ? "FULL" : current.getStatus().name();
            return Optional.of(new ServerSnapshot(current.getName(), current.getAddress(), current.getPort(),
                    ServerStatus.from(status), capacity, online, Instant.ofEpochMilli(current.getStartTime()),
                    Instant.now(), current.getVersion(), onlinePlayers,
                    List.copyOf(current.getTags()), integrations));
        }

        @Override
        public CompletionStage<Optional<ServerSnapshot>> find(final String name) {
            if (name == null || name.isBlank()) return CompletableFuture.failedFuture(
                    new IllegalArgumentException("name must not be blank"));
            return submit(() -> {
                final String value = redis().get(SERVER_PREFIX + name.trim());
                if (value == null || value.isBlank()) return Optional.empty();
                try {
                    return Optional.of(serverSnapshot(value));
                }
                catch (RuntimeException exception) {
                    plugin.getLogger().warning("Ignoring invalid server snapshot: " + exception.getMessage());
                    return Optional.empty();
                }
            });
        }

        @Override
        public CompletionStage<List<ServerSnapshot>> findAll() {
            return submit(() -> {
                final Map<String, ServerSnapshot> result = new LinkedHashMap<>();
                final Set<String> visitedKeys = new HashSet<>();
                redis().forEachMatchingValue(SERVER_PREFIX + "*", (key, json) -> {
                    // Redis SCAN is allowed to return the same key more than once.
                    if (!visitedKeys.add(key)) return true;
                    try { result.put(key, serverSnapshot(json)); }
                    catch (RuntimeException exception) {
                        plugin.getLogger().warning("Ignoring invalid server snapshot: " + exception.getMessage());
                    }
                    return true;
                });
                return List.copyOf(result.values());
            });
        }

        @Override public int totalOnlinePlayers() {
            return plugin.getInstanceMonitor().getPlayerCount();
        }
    }

    private final class PaperMessaging implements MessagingService {
        @Override
        public CompletionStage<Void> sendMessage(final Collection<UUID> recipients, final String message) {
            final List<UUID> ids = RecipientIds.copyOf(recipients);
            Objects.requireNonNull(message, "message");
            if (ids.isEmpty()) return CompletableFuture.completedFuture(null);
            return submit(() -> {
                redis().publishRequired("jadedsync", RedisMessage.encode("player.message",
                        new Document("uuids", ids.stream().map(UUID::toString).toList()).append("message", message)));
                return null;
            });
        }

        @Override
        public CompletionStage<Void> connect(final Collection<UUID> players, final String serverName) {
            final List<UUID> ids = RecipientIds.copyOf(players);
            if (serverName == null || serverName.isBlank()) return CompletableFuture.failedFuture(
                    new IllegalArgumentException("serverName must not be blank"));
            if (ids.isEmpty()) return CompletableFuture.completedFuture(null);
            return submit(() -> {
                redis().publishRequired("jadedsync", RedisMessage.encode("player.connect",
                        new Document("uuids", ids.stream().map(UUID::toString).toList()).append("server", serverName.trim())));
                return null;
            });
        }
    }
}
