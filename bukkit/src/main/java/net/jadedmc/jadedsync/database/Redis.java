/*
 * This file is part of JadedSync, licensed under the MIT License.
 *
 * Copyright (c) JadedMC
 * Copyright (c) contributors
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND.
 */
package net.jadedmc.jadedsync.database;

import net.jadedmc.jadedsync.protocol.RedisMessage;
import net.jadedmc.jadedsync.protocol.SessionScripts;
import net.jadedmc.jadedsync.protocol.PendingMessageLimiter;

import com.google.common.io.ByteArrayDataOutput;
import com.google.common.io.ByteStreams;

import net.jadedmc.jadedsync.JadedSyncBukkitPlugin;
import net.jadedmc.jadedsync.api.integration.Integration;
import net.jadedmc.jadedsync.platform.paper.PaperJadedSync;
import net.jadedmc.jadedsync.api.server.InstanceStatus;
import net.jadedmc.jadedsync.utils.chat.ChatUtils;
import org.bson.Document;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.JedisPubSub;
import redis.clients.jedis.params.ScanParams;
import redis.clients.jedis.resps.ScanResult;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;

/**
 * Manages the connection process to Redis.
 */
public class Redis implements AutoCloseable {
    private static final String SET_PLAYER_IF_SESSION_SCRIPT = SessionScripts.SET_PLAYER_IF_ACTIVE;
    private static final String SET_PLAYER_INTEGRATION_SCRIPT = SessionScripts.SET_PLAYER_INTEGRATION_IF_ACTIVE;
    private static final String DELETE_PLAYER_INTEGRATION_SCRIPT = SessionScripts.DELETE_PLAYER_INTEGRATION_IF_ACTIVE;
    private final JadedSyncBukkitPlugin plugin;
    private final JedisPool jedisPool;
    private final PendingMessageLimiter pendingMessageLimiter = new PendingMessageLimiter(1_024);
    private volatile JedisPubSub subscription;
    private volatile Thread subscriberThread;
    private volatile boolean closed;

    public Redis(@NotNull final JadedSyncBukkitPlugin plugin) {
        this.plugin = plugin;
        if (!isSet()) {
            jedisPool = null;
            return;
        }

        JedisPoolConfig config = new JedisPoolConfig();
        config.setMaxTotal(16);
        config.setMaxIdle(8);
        config.setMinIdle(1);
        config.setBlockWhenExhausted(true);
        config.setMaxWait(java.time.Duration.ofSeconds(2));
        config.setTestOnBorrow(true);

        String host = plugin.getConfigManager().getConfig().getString("Redis.host");
        int port = plugin.getConfigManager().getConfig().getInt("Redis.port");
        String username = plugin.getConfigManager().getConfig().getString("Redis.username");
        String password = plugin.getConfigManager().getConfig().getString("Redis.password");
        // Blank configuration values mean that no Redis ACL credential was supplied.
        // Passing empty strings to Jedis still attempts AUTH and can trigger WRONGPASS.
        username = username == null || username.isBlank() ? null : username;
        password = password == null || password.isBlank() ? null : password;
        // Bound connection establishment and socket reads so Redis outages cannot stall callers indefinitely.
        jedisPool = new JedisPool(config, host, port, 2_000, username, password, false);
        subscribe();
    }

    public boolean isSet() {
        return plugin.getConfigManager().getConfig().getBoolean("Redis.set");
    }

    public JedisPool jedisPool() {
        return jedisPool;
    }

    /** Returns whether this Redis connection manager has been closed. */
    public boolean isClosed() {
        return closed;
    }

    public void publish(String channel, String message) {
        if (jedisPool == null || closed) return;
        try (Jedis publisher = jedisPool.getResource()) {
            publisher.publish(channel, message);
        }
    }

    /**
     * Publishes a message or throws when publishing cannot be attempted.
     * Unlike the legacy best-effort method, this is suitable for completion-stage API operations.
     */
    public void publishRequired(final String channel, final String message) {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(message, "message");
        if (jedisPool == null || closed) {
            throw new IllegalStateException("Redis is not available");
        }
        try (Jedis publisher = jedisPool.getResource()) {
            publisher.publish(channel, message);
        }
    }

    public void publishAsync(@NotNull final String channel, @NotNull final String message) {
        if (closed || jedisPool == null) {
            return;
        }
        try {
            plugin.getAsyncExecutor().execute(() -> {
                if (!closed) {
                    try {
                        publish(channel, message);
                    }
                    catch (RuntimeException exception) {
                        plugin.getLogger().warning("Unable to publish Redis message: " + exception.getMessage());
                    }
                }
            });
        }
        catch (RuntimeException exception) {
            if (!closed) {
                plugin.getLogger().warning("Unable to queue Redis publish: " + exception.getMessage());
            }
        }
    }

    /**
     * Atomically writes a player snapshot only while its proxy-issued session token is current.
     * Returns false when the player has already moved to another backend or disconnected.
     */
    public boolean setPlayerDataIfSession(@NotNull final UUID playerId, @NotNull final String token,
                                          @NotNull final String json) {
        if (jedisPool == null || closed || token.isBlank()) return false;
        try (Jedis jedis = jedisPool.getResource()) {
            final Object result = jedis.eval(SET_PLAYER_IF_SESSION_SCRIPT,
                    List.of("jadedsync:sessions:" + playerId, "jadedsync:players:" + playerId),
                    List.of(token, json));
            return Long.valueOf(1L).equals(result);
        }
    }

    public boolean setPlayerIntegrationDataIfSession(final UUID playerId, final String token,
                                                     final String integrationId, final String json) {
        if (jedisPool == null || closed || token == null || token.isBlank()) return false;
        try (Jedis jedis = jedisPool.getResource()) {
            final Object result = jedis.eval(SET_PLAYER_INTEGRATION_SCRIPT,
                    List.of("jadedsync:sessions:" + playerId, "jadedsync:integrations:players:" + playerId),
                    List.of(token, integrationId, json));
            return Long.valueOf(1L).equals(result);
        }
    }

    public boolean deletePlayerIntegrationDataIfSession(final UUID playerId, final String token,
                                                        final String integrationId) {
        if (jedisPool == null || closed || token == null || token.isBlank()) return false;
        try (Jedis jedis = jedisPool.getResource()) {
            final Object result = jedis.eval(DELETE_PLAYER_INTEGRATION_SCRIPT,
                    List.of("jadedsync:sessions:" + playerId, "jadedsync:integrations:players:" + playerId),
                    List.of(token, integrationId));
            return Long.valueOf(1L).equals(result);
        }
    }

    public Map<String, String> getPlayerIntegrationData(final UUID playerId) {
        if (jedisPool == null || closed) return Map.of();
        try (Jedis jedis = jedisPool.getResource()) {
            return Map.copyOf(jedis.hgetAll("jadedsync:integrations:players:" + playerId));
        }
    }

    public Map<String, String> getServerIntegrationData(final String serverName) {
        if (jedisPool == null || closed) return Map.of();
        try (Jedis jedis = jedisPool.getResource()) {
            return Map.copyOf(jedis.hgetAll("jadedsync:integrations:servers:" + serverName));
        }
    }

    public void setServerIntegrationData(final String serverName, final String integrationId, final String json) {
        if (jedisPool == null || closed) throw new IllegalStateException("Redis is not available");
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.hset("jadedsync:integrations:servers:" + serverName, integrationId, json);
        }
    }

    public void deleteServerIntegrationData(final String serverName, final String integrationId) {
        if (jedisPool == null || closed) throw new IllegalStateException("Redis is not available");
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.hdel("jadedsync:integrations:servers:" + serverName, integrationId);
        }
    }

    public void set(String key, String value) {
        if (jedisPool == null || closed) return;
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.set(key, value);
        }
    }

    public void sadd(String key, String value) {
        if (jedisPool == null || closed) return;
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.sadd(key, value);
        }
    }

    public void del(String key) {
        if (jedisPool == null || closed) {
            return;
        }
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.del(key);
        }
    }

    public boolean exists(@NotNull final String key) {
        if (jedisPool == null || closed) return false;
        try (Jedis jedis = jedisPool.getResource()) {
            return jedis.exists(key);
        }
    }

    public String get(@NotNull final String key) {
        if (jedisPool == null || closed) return null;
        try (Jedis jedis = jedisPool.getResource()) {
            return jedis.get(key);
        }
    }

    /**
     * Reads multiple keys in one Redis round trip.
     *
     * @param keys Keys to read.
     * @return An immutable map containing keys that currently have values.
     */
    public Map<String, String> getMany(@NotNull final Collection<String> keys) {
        if (jedisPool == null || closed || keys.isEmpty()) {
            return Map.of();
        }

        final List<String> keyList = new ArrayList<>(keys);
        try (Jedis jedis = jedisPool.getResource()) {
            final List<String> values = jedis.mget(keyList.toArray(new String[0]));
            final Map<String, String> result = new LinkedHashMap<>();
            for (int i = 0; i < keyList.size(); i++) {
                final String value = values.get(i);
                if (value != null) {
                    result.put(keyList.get(i), value);
                }
            }
            return Collections.unmodifiableMap(result);
        }
    }

    /**
     * Scans matching keys and reads their values in bounded MGET batches.
     *
     * <p>Unlike {@link #keys(String)}, this method does not retain every matching key
     * in memory. Redis SCAN's COUNT is a hint, so each returned page is also split
     * into batches no larger than 256 before values are fetched.</p>
     *
     * @param pattern Redis glob pattern.
     * @param consumer Receives each key and its current non-null value.
     */
    public void forEachMatchingValue(@NotNull final String pattern,
                                     @NotNull final BiPredicate<String, String> consumer) {
        Objects.requireNonNull(pattern, "pattern");
        Objects.requireNonNull(consumer, "consumer");
        if (jedisPool == null || closed) {
            throw new IllegalStateException("Redis is not available");
        }

        final ScanParams params = new ScanParams().match(pattern).count(256);
        try (Jedis jedis = jedisPool.getResource()) {
            String cursor = ScanParams.SCAN_POINTER_START;
            do {
                if (closed) throw new IllegalStateException("Redis is not available");
                final ScanResult<String> result = jedis.scan(cursor, params);
                final List<String> page = result.getResult();
                for (int offset = 0; offset < page.size(); offset += 256) {
                    if (closed) throw new IllegalStateException("Redis is not available");
                    final List<String> batch = page.subList(offset, Math.min(offset + 256, page.size()));
                    final List<String> values = jedis.mget(batch.toArray(String[]::new));
                    for (int i = 0; i < batch.size(); i++) {
                        final String value = values.get(i);
                        if (value != null && !consumer.test(batch.get(i), value)) return;
                    }
                }
                cursor = result.getCursor();
            } while (!ScanParams.SCAN_POINTER_START.equals(cursor));
        }
    }

    /**
     * Iterates matching keys without blocking Redis with the O(N) KEYS command.
     * The returned set is a point-in-time best-effort snapshot while keys may change.
     */
    public Set<String> keys(@NotNull final String pattern) {
        if (jedisPool == null || closed) return Set.of();
        final Set<String> matches = new HashSet<>();
        final ScanParams params = new ScanParams().match(pattern).count(256);
        try (Jedis jedis = jedisPool.getResource()) {
            String cursor = ScanParams.SCAN_POINTER_START;
            do {
                final ScanResult<String> result = jedis.scan(cursor, params);
                matches.addAll(result.getResult());
                cursor = result.getCursor();
            } while (!ScanParams.SCAN_POINTER_START.equals(cursor) && !closed);
        }
        return Collections.unmodifiableSet(matches);
    }

    private void subscribe() {
        subscriberThread = new Thread(() -> {
            while (!closed) {
                try (Jedis jedis = jedisPool.getResource()) {
                    final JedisPubSub listener = new JedisPubSub() {
                        @Override
                        public void onMessage(String channel, String message) {
                            if (closed || !plugin.isEnabled()) {
                                return;
                            }
                            // Bound work waiting for the Bukkit thread. Redis Pub/Sub has no
                            // consumer-side backpressure, so overload must not grow the scheduler queue.
                            if (!pendingMessageLimiter.tryAcquire()) {
                                if (pendingMessageLimiter.shouldLogOverflow()) {
                                    plugin.getLogger().warning("Dropping Redis messages because the Bukkit dispatch queue is full");
                                }
                                return;
                            }
                            try {
                                Bukkit.getScheduler().runTask(plugin, () -> {
                                    try {
                                        handleMessage(message);
                                    }
                                    finally {
                                        pendingMessageLimiter.release();
                                    }
                                });
                            }
                            catch (RuntimeException exception) {
                                pendingMessageLimiter.release();
                                if (!closed) {
                                    plugin.getLogger().warning("Unable to schedule Redis message handling: "
                                            + exception.getMessage());
                                }
                            }
                        }
                    };
                    subscription = listener;
                    jedis.subscribe(listener, "jadedsync");
                }
                catch (RuntimeException exception) {
                    if (!closed) {
                        plugin.getLogger().warning("Redis subscriber disconnected: " + exception.getMessage());
                        try {
                            Thread.sleep(1000L);
                        }
                        catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
                finally {
                    subscription = null;
                }
            }
        }, "JadedSync-Redis-Subscriber");
        subscriberThread.setDaemon(true);
        subscriberThread.start();
    }

    private void handleMessage(final String message) {
        if (closed || !plugin.isEnabled() || message == null || message.isBlank()) {
            return;
        }

        try {
            final RedisMessage.Envelope envelope = RedisMessage.decode(message);
            final Document payload = envelope.payload();

            switch (envelope.type()) {
                case "instance.status" -> {
                    final String statusName = payload.getString("status");
                    final String instanceName = payload.getString("name");
                    if (statusName == null || instanceName == null
                            || !instanceName.equals(plugin.getInstanceMonitor().getCurrentInstance().getName())) {
                        return;
                    }
                    final InstanceStatus status = InstanceStatus.valueOf(statusName);
                    plugin.getInstanceMonitor().getCurrentInstance().setStatus(status);
                }
                case "player.session" -> {
                    final RedisMessage.PlayerSession session = RedisMessage.readPlayerSession(payload);
                    if (plugin.getInstanceMonitor() == null) return;
                    final String currentBackend = plugin.getInstanceMonitor().getCurrentInstance().getName();
                    if (!currentBackend.equals(session.backend())) return;

                    // Pub/Sub can arrive before or after PlayerJoinEvent. Join also reads the
                    // authoritative Redis session key, so this path safely refreshes an already
                    // initialized local object without ever changing its token.
                    final Player player = Bukkit.getPlayer(session.playerId());
                    if (player == null) return;
                    final net.jadedmc.jadedsync.listeners.PlayerJoinListener joinListener =
                            plugin.getPlayerJoinListener();
                    if (joinListener != null) joinListener.onSessionAvailable(player, session.token());
                }
                case "player.connect" -> {
                    final List<UUID> uuids = RedisMessage.readTargetUuids(payload);
                    final String server = payload.getString("server");
                    if (server == null || server.isBlank()) return;
                    for (UUID uuid : uuids) {
                        final Player player = Bukkit.getPlayer(uuid);
                        if (player == null) continue;

                        final ByteArrayDataOutput output = ByteStreams.newDataOutput();
                        output.writeUTF("Connect");
                        output.writeUTF(server);
                        player.sendPluginMessage(plugin, "BungeeCord", output.toByteArray());
                    }
                }
                case "player.message" -> {
                    final List<UUID> uuids = RedisMessage.readTargetUuids(payload);
                    final String chatMessage = payload.getString("message");
                    if (chatMessage == null) return;
                    for (UUID uuid : uuids) {
                        ChatUtils.chat(uuid, chatMessage);
                    }
                }
                case "integration.message" -> {
                    final String integrationId = payload.getString("integration");
                    final String integrationMessage = payload.getString("message");
                    if (integrationId == null || integrationId.isBlank() || integrationMessage == null) return;
                    final Integration integration = plugin.getIntegrationManager().getIntegration(integrationId);
                    if (integration != null) integration.onMessageReceive(integrationMessage);
                    if (plugin.getAPI() instanceof PaperJadedSync paperApi) {
                        paperApi.dispatchIntegrationMessage(integrationId, integrationMessage);
                    }
                }
                default -> plugin.getLogger().warning("Ignoring unsupported Redis message type: " + envelope.type());
            }
        }
        catch (IllegalArgumentException exception) {
            plugin.getLogger().warning("Ignoring invalid Redis message: " + exception.getMessage());
        }
        catch (RuntimeException exception) {
            plugin.getLogger().severe("Error handling Redis message: " + exception.getMessage());
        }
    }

    /**
     * Stops the subscriber before releasing its connection pool.
     * Shutdown is idempotent and bounded so a broken Redis socket cannot hang plugin disable.
     */
    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        boolean interrupted = false;

        final JedisPubSub activeSubscription = subscription;
        if (activeSubscription != null) {
            try {
                activeSubscription.unsubscribe();
            }
            catch (RuntimeException exception) {
                plugin.getLogger().warning("Unable to unsubscribe Redis listener cleanly: "
                        + exception.getMessage());
            }
        }

        final Thread thread = subscriberThread;
        if (thread != null) {
            thread.interrupt();
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (thread.isAlive()) {
                final long remaining = deadline - System.nanoTime();
                if (remaining <= 0) break;
                try {
                    TimeUnit.NANOSECONDS.timedJoin(thread, remaining);
                }
                catch (InterruptedException exception) {
                    interrupted = true;
                    thread.interrupt();
                }
            }
            if (thread.isAlive()) {
                plugin.getLogger().warning("Redis subscriber did not stop within the shutdown timeout");
            }
        }

        try {
            if (jedisPool != null) {
                jedisPool.close();
            }
        }
        finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
