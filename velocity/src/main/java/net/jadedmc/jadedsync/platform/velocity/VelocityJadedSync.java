/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.platform.velocity;

import net.jadedmc.jadedsync.JadedSyncVelocityPlugin;
import net.jadedmc.jadedsync.api.*;
import net.jadedmc.jadedsync.protocol.RedisMessage;
import net.jadedmc.jadedsync.protocol.RecipientIds;
import net.jadedmc.jadedsync.integration.IntegrationRegistry;
import net.jadedmc.jadedsync.api.integration.IntegrationService;
import net.jadedmc.jadedsync.api.integration.IntegrationDataService;
import net.jadedmc.jadedsync.api.integration.NetworkIntegration;
import net.jadedmc.jadedsync.platform.velocity.integration.VelocityIntegration;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import org.bson.Document;
import redis.clients.jedis.Jedis;

import java.util.*;
import java.time.Instant;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Velocity implementation of the platform-neutral JadedSync API. */
public final class VelocityJadedSync implements JadedSync, AutoCloseable {
    private static final String PLAYER_PREFIX = "jadedsync:players:";
    private static final String SERVER_PREFIX = "jadedsync:servers:backend:";
    private static final int BATCH_SIZE = 256;

    private final JadedSyncVelocityPlugin plugin;
    private final ExecutorService executor = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(256), task -> {
                Thread thread = new Thread(task, "JadedSync-API");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    private final AtomicBoolean closed = new AtomicBoolean();
    private final PlayerService players = new Players();
    private final ServerService servers = new Servers();
    private final MessagingService messaging = new Messaging();
    private final IntegrationDataService integrationData;
    private final IntegrationRegistry integrations = new IntegrationRegistry(message -> submit(() -> {
        final String payload = RedisMessage.encode("integration.message",
                new Document("integration", message.integrationId()).append("message", message.message()));
        plugin.getRedis().publishRequired("jadedsync", payload);
        return null;
    }), message -> plugin.getLogger().warn(message));

    public VelocityJadedSync(final JadedSyncVelocityPlugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.integrationData = new VelocityIntegrationData();
    }

    @Override public PlayerService players() { return players; }
    @Override public ServerService servers() { return servers; }
    @Override public MessagingService messaging() { return messaging; }
    @Override public IntegrationService integrations() { return integrations; }
    @Override public IntegrationDataService integrationData() { return integrationData; }

    /** Runs Velocity integration hooks after the new backend session is installed in Redis. */
    public CompletionStage<Void> onPlayerServerConnected(final Player player, final RegisteredServer server) {
        // Capture this event's token before queuing work. If the player transfers again
        // while the callback waits, the Lua write rejects this stale token.
        final String sessionToken = plugin.getPlayerSessionToken(player.getUniqueId());
        return submit(() -> {
            for (final NetworkIntegration integration : integrations.all()) {
                if (!(integration instanceof VelocityIntegration velocityIntegration)) continue;
                try {
                    velocityIntegration.onPlayerServerConnected(player, server);
                    final String playerJson = velocityIntegration.collectPlayerData(player);
                    if (playerJson != null && !playerJson.isBlank() && sessionToken != null) {
                        final boolean stored = plugin.getRedis().setPlayerIntegrationDataIfSession(
                                player.getUniqueId(), sessionToken, integration.id(), validateJsonObject(playerJson));
                        if (!stored) {
                            plugin.getLogger().debug("Skipped stale player integration data from {} for {}",
                                    integration.id(), player.getUniqueId());
                        }
                    }
                    final String serverJson = velocityIntegration.collectServerData(server);
                    if (serverJson != null && !serverJson.isBlank()) {
                        integrationData.setServerData(server.getServerInfo().getName(), integration.id(), serverJson)
                                .exceptionally(failure -> {
                                    plugin.getLogger().warn("Unable to store backend integration data for {}: {}",
                                            integration.id(), failure.getMessage());
                                    return null;
                                });
                    }
                }
                catch (RuntimeException exception) {
                    plugin.getLogger().warn("Velocity integration {} failed during server connection: {}",
                            integration.id(), exception.getMessage());
                }
            }
            return null;
        });
    }

    /** Runs Velocity integration disconnect hooks on the bounded API worker. */
    public CompletionStage<Void> onPlayerDisconnect(final Player player) {
        return submit(() -> {
            for (final NetworkIntegration integration : integrations.all()) {
                if (!(integration instanceof VelocityIntegration velocityIntegration)) continue;
                try {
                    velocityIntegration.onPlayerDisconnect(player);
                }
                catch (RuntimeException exception) {
                    plugin.getLogger().warn("Velocity integration {} failed during disconnect: {}",
                            integration.id(), exception.getMessage());
                }
            }
            return null;
        });
    }

    /** Queues integration callbacks away from the Redis subscriber thread. */
    public CompletionStage<Void> dispatchIntegrationMessage(final String integrationId, final String message) {
        return submit(() -> {
            integrations.dispatchMessage(integrationId, message);
            return null;
        });
    }

    private static final class ApiTask<T> implements Runnable {
        private final java.util.function.Supplier<T> operation;
        private final CompletableFuture<T> result;

        private ApiTask(final java.util.function.Supplier<T> operation, final CompletableFuture<T> result) {
            this.operation = operation;
            this.result = result;
        }

        @Override
        public void run() {
            try {
                result.complete(operation.get());
            }
            catch (Throwable failure) {
                // Never leave a caller's CompletionStage unresolved if an unexpected
                // task failure terminates this worker. Preserve fatal JVM errors.
                result.completeExceptionally(failure);
                if (failure instanceof Error error) throw error;
            }
        }

        private void rejectBeforeStart(final String reason) {
            result.completeExceptionally(new RejectedExecutionException(reason));
        }
    }

    private <T> CompletionStage<T> submit(final java.util.function.Supplier<T> operation) {
        if (closed.get()) return CompletableFuture.failedFuture(new IllegalStateException("JadedSync API is closed"));
        final CompletableFuture<T> result = new CompletableFuture<>();
        // Accepted tasks retain their result handle so shutdownNow() can fail any
        // queued work it removes instead of leaving callers waiting forever.
        final ApiTask<T> task = new ApiTask<>(operation, result);
        try {
            executor.execute(task);
        }
        catch (RejectedExecutionException exception) {
            result.completeExceptionally(exception);
        }
        return result;
    }

    private void rejectAbandonedTasks(final List<Runnable> abandonedTasks, final String reason) {
        for (Runnable task : abandonedTasks) {
            if (task instanceof ApiTask<?> apiTask) {
                apiTask.rejectBeforeStart(reason);
            }
        }
    }

    private <T> T withRedis(final java.util.function.Function<Jedis, T> action) {
        final var redis = plugin.getRedis();
        if (redis == null || redis.isClosed()) {
            throw new IllegalStateException("Redis is not available");
        }
        try (Jedis jedis = redis.jedisPool().getResource()) {
            return action.apply(jedis);
        }
    }

    private PlayerSnapshot playerSnapshot(final String json, final Jedis jedis) {
        final Document document = Document.parse(json);
        final Map<String, String> integrations = new HashMap<>();
        final Object integrationsValue = document.get("integrations");
        final Document stored = integrationsValue instanceof Document value ? value : null;
        if (stored != null) stored.forEach((key, value) -> {
            if (!key.isBlank() && value instanceof Document data) integrations.put(key, data.toJson());
        });
        integrations.putAll(jedis.hgetAll("jadedsync:integrations:players:" + document.getString("uuid")));
        return new PlayerSnapshot(UUID.fromString(Objects.requireNonNull(document.getString("uuid"), "Player UUID missing")),
                Objects.requireNonNull(document.getString("name"), "Player name missing"),
                document.getString("skin"), Instant.ofEpochMilli(longValue(document.get("joinedTime"), 0L)),
                document.getString("server"), integrations);
    }

    private static int integerValue(final Object value, final int fallback) {
        if (!(value instanceof Number number)) return fallback;
        final double numeric = number.doubleValue();
        if (!Double.isFinite(numeric) || numeric < Integer.MIN_VALUE || numeric > Integer.MAX_VALUE) {
            return fallback;
        }
        return number.intValue();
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

    private ServerSnapshot serverSnapshot(final String json, final Jedis jedis) {
        final Document document = Document.parse(json);
        final List<UUID> playerIds = new ArrayList<>();
        final List<?> storedPlayers = document.getList("players", Object.class);
        if (storedPlayers != null) for (Object value : storedPlayers) {
            if (!(value instanceof String id)) continue;
            try { playerIds.add(UUID.fromString(id)); } catch (RuntimeException ignored) { }
        }
        final List<String> tags = new ArrayList<>();
        final List<?> storedTags = document.getList("tags", Object.class);
        if (storedTags != null) for (Object value : storedTags) {
            if (value instanceof String tag && !tag.isBlank()) tags.add(tag);
        }
        final int capacity = Math.max(0, integerValue(document.get("capacity"), 0));
        final int online = Math.max(0, integerValue(document.get("online"), 0));
        final long heartbeat = longValue(document.get("heartbeat"), 0L);
        final ServerStatus status = serverStatus(document.getString("status"), heartbeat, capacity, online);
        final Map<String, String> integrations = new HashMap<>();
        final Object integrationsValue = document.get("integrations");
        final Document stored = integrationsValue instanceof Document value ? value : null;
        if (stored != null) stored.forEach((key, value) -> {
            if (!key.isBlank() && value instanceof Document data) integrations.put(key, data.toJson());
        });
        integrations.putAll(jedis.hgetAll("jadedsync:integrations:servers:" + document.getString("serverName")));
        return new ServerSnapshot(Objects.requireNonNull(document.getString("serverName"), "Server name missing"),
                Objects.requireNonNull(document.getString("address"), "Server address missing"),
                integerValue(document.get("port"), 0), status,
                capacity, online,
                Instant.ofEpochMilli(longValue(document.get("startTime"), 0L)),
                Instant.ofEpochMilli(heartbeat),
                document.getString("version"), playerIds, tags, integrations);
    }

    /**
     * Mirrors Paper's derived server status so both platform adapters expose
     * the same health and capacity semantics for shared Redis metadata.
     */
    private ServerStatus serverStatus(final String storedStatus, final long heartbeat,
                                final int capacity, final int online) {
        if (ServerHeartbeat.isStale(heartbeat, System.currentTimeMillis())) {
            return ServerStatus.UNRESPONSIVE;
        }
        if (capacity > 0 && online >= capacity) {
            return ServerStatus.FULL;
        }
        if (storedStatus == null) {
            return ServerStatus.ONLINE;
        }
        return ServerStatus.from(storedStatus);
    }

    private final class VelocityIntegrationData implements IntegrationDataService {
        @Override public CompletionStage<Boolean> setPlayerData(UUID playerId, String integrationId, String json) {
            Objects.requireNonNull(playerId, "playerId");
            final String id = validateIntegrationId(integrationId), value = validateJsonObject(json);
            return submit(() -> {
                final String token = plugin.getPlayerSessionToken(playerId);
                return token != null && plugin.getRedis().setPlayerIntegrationDataIfSession(playerId, token, id, value);
            });
        }
        @Override public CompletionStage<Boolean> removePlayerData(UUID playerId, String integrationId) {
            Objects.requireNonNull(playerId, "playerId");
            final String id = validateIntegrationId(integrationId);
            return submit(() -> {
                final String token = plugin.getPlayerSessionToken(playerId);
                return token != null && plugin.getRedis().deletePlayerIntegrationDataIfSession(playerId, token, id);
            });
        }
        @Override public CompletionStage<Void> setServerData(String serverName, String integrationId, String json) {
            final String server = validateServerName(serverName), id = validateIntegrationId(integrationId);
            final String value = validateJsonObject(json);
            return submit(() -> { plugin.getRedis().setServerIntegrationData(server, id, value); return null; });
        }
        @Override public CompletionStage<Void> removeServerData(String serverName, String integrationId) {
            final String server = validateServerName(serverName), id = validateIntegrationId(integrationId);
            return submit(() -> { plugin.getRedis().deleteServerIntegrationData(server, id); return null; });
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

    private final class Players implements PlayerService {
        @Override public CompletionStage<Optional<PlayerSnapshot>> find(final UUID playerId) {
            Objects.requireNonNull(playerId, "playerId");
            return submit(() -> withRedis(jedis -> Optional.ofNullable(jedis.get(PLAYER_PREFIX + playerId))
                    .filter(json -> !json.isBlank()).map(json -> VelocityJadedSync.this.playerSnapshot(json, jedis))));
        }

        @Override public CompletionStage<Optional<PlayerSnapshot>> findByName(final String name) {
            if (name == null || name.isBlank()) return CompletableFuture.failedFuture(
                    new IllegalArgumentException("name must not be blank"));
            return submit(() -> withRedis(jedis -> {
                String cursor = "0";
                do {
                    var scan = jedis.scan(cursor, new redis.clients.jedis.params.ScanParams().match(PLAYER_PREFIX + "*").count(BATCH_SIZE));
                    final List<String> keys = scan.getResult();
                    for (int offset = 0; offset < keys.size(); offset += BATCH_SIZE) {
                        final List<String> batch = keys.subList(offset, Math.min(offset + BATCH_SIZE, keys.size()));
                        final List<String> values = jedis.mget(batch.toArray(String[]::new));
                        for (String json : values) {
                            if (json == null || json.isBlank()) continue;
                            try {
                                PlayerSnapshot snapshot = playerSnapshot(json, jedis);
                                if (snapshot.name().equalsIgnoreCase(name.trim())) return Optional.of(snapshot);
                            }
                            catch (RuntimeException ignored) { }
                        }
                    }
                    cursor = scan.getCursor();
                } while (!"0".equals(cursor));
                return Optional.empty();
            }));
        }

        @Override public CompletionStage<List<PlayerSnapshot>> findAll(final Collection<UUID> playerIds) {
            final List<UUID> ids = List.copyOf(new LinkedHashSet<>(
                    Objects.requireNonNull(playerIds, "playerIds")));
            return submit(() -> withRedis(jedis -> {
                final List<PlayerSnapshot> result = new ArrayList<>();
                for (int offset = 0; offset < ids.size(); offset += BATCH_SIZE) {
                    final List<String> keys = ids.subList(offset, Math.min(offset + BATCH_SIZE, ids.size()))
                            .stream().map(id -> PLAYER_PREFIX + id).toList();
                    final List<String> values = jedis.mget(keys.toArray(String[]::new));
                    for (String json : values) if (json != null && !json.isBlank()) {
                        try { result.add(playerSnapshot(json, jedis)); } catch (RuntimeException ignored) { }
                    }
                }
                return List.copyOf(result);
            }));
        }
    }

    private final class Servers implements ServerService {
        /**
         * A proxy has no single current backend, so this platform-specific value is empty.
         */
        @Override public Optional<ServerSnapshot> current() {
            return Optional.empty();
        }

        @Override public CompletionStage<Optional<ServerSnapshot>> find(final String name) {
            if (name == null || name.isBlank()) return CompletableFuture.failedFuture(
                    new IllegalArgumentException("name must not be blank"));
            return submit(() -> withRedis(jedis -> {
                final String json = jedis.get(SERVER_PREFIX + name.trim());
                if (json == null || json.isBlank()) return Optional.empty();
                try {
                    return Optional.of(serverSnapshot(json, jedis));
                }
                catch (RuntimeException ignored) {
                    return Optional.empty();
                }
            }));
        }

        @Override public CompletionStage<List<ServerSnapshot>> findAll() {
            return submit(() -> withRedis(jedis -> {
                final Map<String, ServerSnapshot> result = new LinkedHashMap<>();
                final Set<String> visitedKeys = new HashSet<>();
                String cursor = "0";
                do {
                    var scan = jedis.scan(cursor, new redis.clients.jedis.params.ScanParams().match(SERVER_PREFIX + "*").count(BATCH_SIZE));
                    final List<String> keys = scan.getResult().stream().filter(visitedKeys::add).toList();
                    for (int offset = 0; offset < keys.size(); offset += BATCH_SIZE) {
                        final List<String> batch = keys.subList(offset, Math.min(offset + BATCH_SIZE, keys.size()));
                        final List<String> values = jedis.mget(batch.toArray(String[]::new));
                        for (int i = 0; i < batch.size(); i++) {
                            final String json = values.get(i);
                            if (json == null || json.isBlank()) continue;
                            try { result.put(batch.get(i), serverSnapshot(json, jedis)); }
                            catch (RuntimeException ignored) { }
                        }
                    }
                    cursor = scan.getCursor();
                } while (!"0".equals(cursor));
                return List.copyOf(result.values());
            }));
        }

        @Override public int totalOnlinePlayers() {
            return plugin.getProxyServer().getAllPlayers().size();
        }
    }

    private final class Messaging implements MessagingService {
        @Override public CompletionStage<Void> sendMessage(final Collection<UUID> recipients, final String message) {
            final List<UUID> ids = RecipientIds.copyOf(recipients);
            Objects.requireNonNull(message, "message");
            if (ids.isEmpty()) return CompletableFuture.completedFuture(null);
            return submit(() -> {
                final String payload = RedisMessage.encode("player.message",
                        new Document("uuids", ids.stream().map(UUID::toString).toList()).append("message", message));
                plugin.getRedis().publishRequired("jadedsync", payload);
                return null;
            });
        }

        @Override public CompletionStage<Void> connect(final Collection<UUID> players, final String serverName) {
            final List<UUID> ids = RecipientIds.copyOf(players);
            if (serverName == null || serverName.isBlank()) return CompletableFuture.failedFuture(
                    new IllegalArgumentException("serverName must not be blank"));
            if (ids.isEmpty()) return CompletableFuture.completedFuture(null);
            return submit(() -> {
                final String payload = RedisMessage.encode("player.connect",
                        new Document("uuids", ids.stream().map(UUID::toString).toList())
                                .append("server", serverName.trim()));
                plugin.getRedis().publishRequired("jadedsync", payload);
                return null;
            });
        }
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        executor.shutdown();

        boolean interrupted = false;
        boolean terminated = false;
        try {
            terminated = executor.awaitTermination(5, TimeUnit.SECONDS);
            if (!terminated) {
                final List<Runnable> abandonedTasks = executor.shutdownNow();
                rejectAbandonedTasks(abandonedTasks, "JadedSync API shutdown timed out before this operation started");
                plugin.getLogger().warn("Velocity API did not drain within the shutdown timeout; "
                        + abandonedTasks.size() + " queued task(s) were not started.");
                terminated = executor.awaitTermination(2, TimeUnit.SECONDS);
            }
        }
        catch (InterruptedException exception) {
            interrupted = true;
            final List<Runnable> abandonedTasks = executor.shutdownNow();
            rejectAbandonedTasks(abandonedTasks, "JadedSync API shutdown was interrupted before this operation started");
            plugin.getLogger().warn("Velocity API shutdown was interrupted; "
                    + abandonedTasks.size() + " queued task(s) were not started.");
            try {
                terminated = executor.awaitTermination(2, TimeUnit.SECONDS);
            }
            catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        finally {
            if (!terminated) {
                plugin.getLogger().warn("Velocity API workers are still running; Redis shutdown may interrupt in-flight operations.");
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
