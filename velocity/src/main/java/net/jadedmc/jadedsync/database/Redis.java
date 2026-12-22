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

import net.jadedmc.jadedsync.api.ServerHeartbeat;
import net.jadedmc.jadedsync.protocol.RedisMessage;
import net.jadedmc.jadedsync.protocol.SessionScripts;
import net.jadedmc.jadedsync.protocol.PendingMessageLimiter;
import net.jadedmc.jadedsync.protocol.SessionTransitionRetryPolicy;

import com.velocitypowered.api.proxy.server.ServerInfo;
import net.jadedmc.jadedsync.JadedSyncVelocityPlugin;
import org.bson.Document;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.JedisPubSub;
import redis.clients.jedis.params.ScanParams;
import redis.clients.jedis.resps.ScanResult;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Manages the Redis connection and proxy registration subscription.
 */
public class Redis implements AutoCloseable {
    private static final String INSTALL_SESSION_SCRIPT = SessionScripts.INSTALL;
    private static final String DELETE_SESSION_SCRIPT = SessionScripts.DELETE_IF_ACTIVE;
    private static final String SET_PLAYER_INTEGRATION_SCRIPT = SessionScripts.SET_PLAYER_INTEGRATION_IF_ACTIVE;
    private static final String DELETE_PLAYER_INTEGRATION_SCRIPT = SessionScripts.DELETE_PLAYER_INTEGRATION_IF_ACTIVE;
    private final JadedSyncVelocityPlugin plugin;
    private final JedisPool jedisPool;
    private final ExecutorService messageExecutor;
    // Velocity scheduler tasks are asynchronous and may overlap; serialize proxy server mutations here.
    private final ExecutorService serverLifecycleExecutor;
    private final PendingMessageLimiter pendingMessageLimiter = new PendingMessageLimiter(1_024);
    // Accessed only from serverLifecycleExecutor tasks.
    private final Map<String, ServerInfo> registeredServers = new HashMap<>();
    private volatile JedisPubSub subscription;
    private volatile Thread subscriberThread;
    private volatile boolean closed;

    public Redis(final JadedSyncVelocityPlugin plugin) {
        this.plugin = plugin;
        this.messageExecutor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(512), runnable -> {
                    final Thread thread = new Thread(runnable, "JadedSync-Redis-Messages");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        this.serverLifecycleExecutor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1_024), runnable -> {
                    final Thread thread = new Thread(runnable, "JadedSync-Server-Lifecycle");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());

        JedisPoolConfig config = new JedisPoolConfig();
        config.setMaxTotal(16);
        config.setMaxIdle(8);
        config.setMinIdle(1);
        config.setBlockWhenExhausted(true);
        config.setMaxWait(Duration.ofSeconds(2));
        config.setTestOnBorrow(true);

        String host = plugin.getConfig().getString("Redis.host");
        int port = plugin.getConfig().getInt("Redis.port");
        String username = plugin.getConfig().getString("Redis.username");
        String password = plugin.getConfig().getString("Redis.password");
        // Blank configuration values mean that no Redis ACL credential was supplied.
        // Passing empty strings to Jedis still attempts AUTH and can trigger WRONGPASS.
        username = username == null || username.isBlank() ? null : username;
        password = password == null || password.isBlank() ? null : password;
        // Bound connection establishment and socket reads during Redis outages.
        jedisPool = new JedisPool(config, host, port, 2_000, username, password, false);
        subscribe();
    }

    public JedisPool jedisPool() {
        return jedisPool;
    }

    /** Returns whether this Redis connection manager has been closed. */
    public boolean isClosed() {
        return closed;
    }

    public void publish(String channel, String message) {
        if (closed) return;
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
        if (closed) {
            throw new IllegalStateException("Redis is closed");
        }
        try (Jedis publisher = jedisPool.getResource()) {
            publisher.publish(channel, message);
        }
    }

    public boolean setPlayerIntegrationDataIfSession(final java.util.UUID playerId, final String token,
                                                     final String integrationId, final String json) {
        if (closed || token == null || token.isBlank()) return false;
        try (Jedis jedis = jedisPool.getResource()) {
            final Object result = jedis.eval(SET_PLAYER_INTEGRATION_SCRIPT,
                    java.util.List.of("jadedsync:sessions:" + playerId,
                            "jadedsync:integrations:players:" + playerId),
                    java.util.List.of(token, integrationId, json));
            return Long.valueOf(1L).equals(result);
        }
    }

    public boolean deletePlayerIntegrationDataIfSession(final java.util.UUID playerId, final String token,
                                                        final String integrationId) {
        if (closed || token == null || token.isBlank()) return false;
        try (Jedis jedis = jedisPool.getResource()) {
            final Object result = jedis.eval(DELETE_PLAYER_INTEGRATION_SCRIPT,
                    java.util.List.of("jadedsync:sessions:" + playerId,
                            "jadedsync:integrations:players:" + playerId),
                    java.util.List.of(token, integrationId));
            return Long.valueOf(1L).equals(result);
        }
    }

    public Map<String, String> getPlayerIntegrationData(final java.util.UUID playerId) {
        if (closed) return Map.of();
        try (Jedis jedis = jedisPool.getResource()) {
            return Map.copyOf(jedis.hgetAll("jadedsync:integrations:players:" + playerId));
        }
    }

    public Map<String, String> getServerIntegrationData(final String serverName) {
        if (closed) return Map.of();
        try (Jedis jedis = jedisPool.getResource()) {
            return Map.copyOf(jedis.hgetAll("jadedsync:integrations:servers:" + serverName));
        }
    }

    public void setServerIntegrationData(final String serverName, final String integrationId, final String json) {
        if (closed) throw new IllegalStateException("Redis is not available");
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.hset("jadedsync:integrations:servers:" + serverName, integrationId, json);
        }
    }

    public void deleteServerIntegrationData(final String serverName, final String integrationId) {
        if (closed) throw new IllegalStateException("Redis is not available");
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.hdel("jadedsync:integrations:servers:" + serverName, integrationId);
        }
    }

    public void set(String key, String value) {
        if (closed) return;
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.set(key, value);
        }
    }

    public void sadd(String key, String value) {
        if (closed) return;
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.sadd(key, value);
        }
    }

    public void del(String key) {
        if (closed) return;
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.del(key);
        }
    }

    /**
     * Atomically installs the active backend-session token and publishes its notification.
     * Session transitions share the single message executor, preserving proxy event order.
     */
    public void installPlayerSessionAsync(final java.util.UUID playerId, final String token,
                                          final String backend) {
        installPlayerSessionAsync(playerId, token, backend, () -> {});
    }

    /** Runs the callback only after Redis has accepted the current session installation. */
    public void installPlayerSessionAsync(final java.util.UUID playerId, final String token,
                                          final String backend, final Runnable afterInstall) {
        if (closed) return;
        Objects.requireNonNull(afterInstall, "afterInstall");
        final String sessionKey = "jadedsync:sessions:" + playerId;
        final String backendKey = "jadedsync:session-backends:" + playerId;
        final String notification = RedisMessage.encode("player.session",
                new org.bson.Document("uuid", playerId.toString())
                        .append("token", token).append("backend", backend));
        submitSessionTransition(playerId, "install",
                () -> token.equals(plugin.getPlayerSessionToken(playerId)),
                jedis -> {
                    jedis.eval(INSTALL_SESSION_SCRIPT,
                            java.util.List.of(sessionKey, backendKey, "jadedsync"),
                            java.util.List.of(token, backend, notification));
                    plugin.getLogger().info("Installed JadedSync session for player " + playerId
                            + " on backend '" + backend + "'");
                    try {
                        afterInstall.run();
                    }
                    catch (RuntimeException exception) {
                        plugin.getLogger().warn("Post-install integration dispatch failed for {}: {}",
                                playerId, exception.getMessage());
                    }
                }, 0);
    }

    /** Deletes the session and active player cache only if the supplied token is still current. */
    public void deletePlayerSessionAsync(final java.util.UUID playerId, final String token) {
        if (closed || token == null) return;
        submitSessionTransition(playerId, "cleanup",
                () -> plugin.getPlayerSessionToken(playerId) == null,
                jedis -> jedis.eval(DELETE_SESSION_SCRIPT,
                        java.util.List.of("jadedsync:sessions:" + playerId,
                                "jadedsync:session-backends:" + playerId,
                                "jadedsync:players:" + playerId,
                                "jadedsync:integrations:players:" + playerId),
                        java.util.List.of(token)), 0);
    }

    /**
     * Submits an ordered session transition with bounded retries for Redis failures and
     * executor saturation. A retry is discarded if a newer proxy session has superseded it.
     * The actual Redis operation always runs on the single message executor.
     */
    private void submitSessionTransition(final java.util.UUID playerId, final String operation,
                                          final BooleanSupplier stillCurrent,
                                          final Consumer<Jedis> redisOperation, final int attempt) {
        if (closed || !stillCurrent.getAsBoolean()) return;
        try {
            messageExecutor.execute(() -> {
                // Tasks accepted in event order must run even if a later disconnect has
                // already updated the local registry; their following cleanup is queued
                // behind them. Only delayed retries from rejected submissions are fenced.
                if (attempt > 0 && !stillCurrent.getAsBoolean()) return;
                for (int redisAttempt = 0; redisAttempt < SessionTransitionRetryPolicy.MAX_REDIS_ATTEMPTS; redisAttempt++) {
                    try (Jedis jedis = jedisPool.getResource()) {
                        redisOperation.accept(jedis);
                        return;
                    }
                    catch (RuntimeException exception) {
                        if (redisAttempt == SessionTransitionRetryPolicy.MAX_REDIS_ATTEMPTS - 1) {
                            plugin.getLogger().warn("Unable to {} player session for {} after {} attempts: {}",
                                    operation, playerId, SessionTransitionRetryPolicy.MAX_REDIS_ATTEMPTS, exception.getMessage());
                            return;
                        }
                        try {
                            TimeUnit.MILLISECONDS.sleep(SessionTransitionRetryPolicy.redisRetryDelayMillis(redisAttempt));
                        }
                        catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            plugin.getLogger().warn("Interrupted while retrying {} for player {}",
                                    operation, playerId);
                            return;
                        }
                    }
                }
            });
        }
        catch (RuntimeException exception) {
            retrySessionTransition(playerId, operation, stillCurrent, redisOperation,
                    attempt, exception);
        }
    }

    private void retrySessionTransition(final java.util.UUID playerId, final String operation,
                                        final BooleanSupplier stillCurrent,
                                        final Consumer<Jedis> redisOperation, final int attempt,
                                        final RuntimeException cause) {
        if (closed || !stillCurrent.getAsBoolean()) return;
        if (!SessionTransitionRetryPolicy.shouldRetryQueueSubmission(attempt)) {
            plugin.getLogger().warn("Unable to queue {} for player {} after {} attempts: {}",
                    operation, playerId, attempt + 1, cause.getMessage());
            return;
        }

        final long delayMillis = SessionTransitionRetryPolicy.queueRetryDelayMillis(attempt);
        CompletableFuture.delayedExecutor(delayMillis, TimeUnit.MILLISECONDS).execute(() ->
                submitSessionTransition(playerId, operation, stillCurrent, redisOperation, attempt + 1));
    }

    public void delAsync(String key) {
        if (closed) return;
        try {
            messageExecutor.execute(() -> {
                // Do not call del(key) here: close() marks the service closed before
                // draining accepted tasks, and the synchronous method would then skip
                // this already-accepted deletion.
                try (Jedis jedis = jedisPool.getResource()) {
                    jedis.del(key);
                }
                catch (RuntimeException exception) {
                    plugin.getLogger().warn("Unable to delete Redis key {}: {}",
                            key, exception.getMessage());
                }
            });
        }
        catch (RuntimeException exception) {
            if (!closed) {
                plugin.getLogger().warn("Unable to queue Redis deletion: {}", exception.getMessage());
            }
        }
    }

    private void subscribe() {
        subscriberThread = new Thread(() -> {
            while (!closed) {
                try (Jedis jedis = jedisPool.getResource()) {
                    final JedisPubSub listener = new JedisPubSub() {
                        @Override
                        public void onSubscribe(String channel, int subscribedChannels) {
                            // Pub/Sub has no replay. Rebuild proxy registrations from the
                            // latest backend heartbeats whenever this subscription is restored.
                            reconcileServers();
                        }

                        @Override
                        public void onMessage(String channel, String message) {
                            if (closed || message == null || message.isBlank()) return;
                            // Pub/sub callbacks only validate the envelope and enqueue a
                            // Velocity scheduler task. Keep this path independent from the
                            // ordered Redis transition worker so a slow Redis retry cannot
                            // fill its queue and silently drop server lifecycle notifications.
                            handleMessage(message);
                        }
                    };
                    subscription = listener;
                    jedis.subscribe(listener, "jadedsync");
                }
                catch (RuntimeException exception) {
                    if (!closed) {
                        plugin.getLogger().warn("Redis subscriber disconnected: {}", exception.getMessage());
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
        if (closed) return;

        try {
            final RedisMessage.Envelope envelope = RedisMessage.decode(message);
            final Document payload = envelope.payload();
            if (envelope.type().equals("integration.message")) {
                final String integrationId = payload.getString("integration");
                final String integrationMessage = payload.getString("message");
                if (integrationId == null || integrationId.isBlank() || integrationMessage == null) {
                    plugin.getLogger().warn("Ignoring incomplete integration message payload");
                    return;
                }
                if (plugin.getAPI() instanceof net.jadedmc.jadedsync.platform.velocity.VelocityJadedSync api) {
                    api.dispatchIntegrationMessage(integrationId, integrationMessage)
                            .exceptionally(failure -> {
                                plugin.getLogger().warn("Unable to dispatch integration message for {}: {}",
                                        integrationId, failure.getMessage());
                                return null;
                            });
                }
                return;
            }
            if (!envelope.type().equals("server.register") && !envelope.type().equals("server.unregister")) {
                return;
            }
            final String name = payload.getString("name");
            final String address = payload.getString("address");
            final Integer port = payload.getInteger("port");
            if (name == null || name.isBlank() || address == null || address.isBlank()
                    || port == null || port < 1 || port > 65535) {
                plugin.getLogger().warn("Ignoring incomplete server lifecycle payload");
                return;
            }

            final ServerInfo server = new ServerInfo(name, new InetSocketAddress(address, port));
            if (!pendingMessageLimiter.tryAcquire()) {
                if (pendingMessageLimiter.shouldLogOverflow()) {
                    plugin.getLogger().warn("Dropping Redis server lifecycle messages because the Velocity dispatch queue is full");
                }
                return;
            }
            try {
                serverLifecycleExecutor.execute(() -> {
                    try {
                        if (closed) return;
                        if (envelope.type().equals("server.register")) {
                            final ServerInfo registered = registeredServers.get(name);
                            if (registered != null) {
                                // A backend can restart at a new address while retaining its
                                // logical name. Replace only the registration we own.
                                if (!registered.getAddress().equals(server.getAddress())) {
                                    plugin.getProxyServer().unregisterServer(registered);
                                    plugin.getProxyServer().registerServer(server);
                                    registeredServers.put(name, server);
                                }
                            }
                            else if (plugin.getProxyServer().getServer(name).isEmpty()) {
                                // Never take ownership of a statically configured or
                                // third-party registration with the same name.
                                plugin.getProxyServer().registerServer(server);
                                registeredServers.put(name, server);
                            }
                        }
                        else {
                            // Ignore stale unregister events for an older backend address.
                            // Only remove the exact registration this manager currently owns.
                            final ServerInfo registered = registeredServers.get(name);
                            if (registered != null && registered.getAddress().equals(server.getAddress())) {
                                registeredServers.remove(name);
                                plugin.getProxyServer().unregisterServer(registered);
                            }
                        }
                    }
                    catch (RuntimeException exception) {
                        plugin.getLogger().warn("Unable to apply Redis server lifecycle update for {}: {}",
                                name, exception.getMessage());
                    }
                    finally {
                        pendingMessageLimiter.release();
                    }
                });
            }
            catch (RuntimeException exception) {
                pendingMessageLimiter.release();
                throw exception;
            }
        }
        catch (IllegalArgumentException exception) {
            plugin.getLogger().warn("Ignoring invalid Redis message: {}", exception.getMessage());
        }
        catch (RuntimeException exception) {
            plugin.getLogger().warn("Unable to process Redis message: {}", exception.getMessage());
        }
    }


    /**
     * Reconciles proxy registrations with live Paper backend heartbeat records.
     * Runs on the subscriber thread for Redis reads, then applies the complete
     * snapshot on the single-threaded lifecycle executor.
     */
    private void reconcileServers() {
        if (closed) return;
        final Map<String, ServerInfo> activeServers = new HashMap<>();
        final long now = System.currentTimeMillis();
        final ScanParams params = new ScanParams().match("jadedsync:servers:backend:*").count(256);
        try (Jedis jedis = jedisPool.getResource()) {
            final List<String> keys = new ArrayList<>();
            String cursor = ScanParams.SCAN_POINTER_START;
            do {
                final ScanResult<String> result = jedis.scan(cursor, params);
                keys.addAll(result.getResult());
                cursor = result.getCursor();
            } while (!ScanParams.SCAN_POINTER_START.equals(cursor) && !closed);

            for (int offset = 0; offset < keys.size(); offset += 256) {
                final List<String> batch = keys.subList(offset, Math.min(offset + 256, keys.size()));
                final List<String> values = jedis.mget(batch.toArray(new String[0]));
                for (int i = 0; i < batch.size(); i++) {
                    final String json = values.get(i);
                    if (json == null) continue;
                    try {
                        final Document record = Document.parse(json);
                        final String name = record.getString("serverName");
                        final String address = record.getString("address");
                        final Integer port = record.getInteger("port");
                        final Long heartbeat = record.getLong("heartbeat");
                        if (name == null || name.isBlank() || address == null || address.isBlank()
                                || port == null || port < 1 || port > 65535 || heartbeat == null
                                || ServerHeartbeat.isStale(heartbeat, now)) {
                            continue;
                        }
                        activeServers.put(name, new ServerInfo(name, new InetSocketAddress(address, port)));
                    }
                    catch (RuntimeException exception) {
                        plugin.getLogger().warn("Ignoring invalid backend heartbeat at {}: {}",
                                batch.get(i), exception.getMessage());
                    }
                }
            }
        }
        catch (RuntimeException exception) {
            if (!closed) {
                plugin.getLogger().warn("Unable to reconcile backend registrations from Redis: {}",
                        exception.getMessage());
            }
            return;
        }

        if (!pendingMessageLimiter.tryAcquire()) {
            if (pendingMessageLimiter.shouldLogOverflow()) {
                plugin.getLogger().warn("Unable to queue backend registration reconciliation: dispatch queue is full");
            }
            return;
        }
        try {
            serverLifecycleExecutor.execute(() -> {
                try {
                    if (closed) return;
                    for (String name : new HashSet<>(registeredServers.keySet())) {
                        if (!activeServers.containsKey(name)) {
                            final ServerInfo previous = registeredServers.remove(name);
                            if (previous != null) {
                                plugin.getProxyServer().unregisterServer(previous);
                            }
                        }
                    }
                    for (Map.Entry<String, ServerInfo> entry : activeServers.entrySet()) {
                        final String name = entry.getKey();
                        final ServerInfo active = entry.getValue();
                        final ServerInfo registered = registeredServers.get(name);
                        if (registered != null) {
                            if (!registered.getAddress().equals(active.getAddress())) {
                                plugin.getProxyServer().unregisterServer(registered);
                                plugin.getProxyServer().registerServer(active);
                                registeredServers.put(name, active);
                            }
                            continue;
                        }
                        if (plugin.getProxyServer().getServer(name).isPresent()) {
                            continue;
                        }
                        plugin.getProxyServer().registerServer(active);
                        registeredServers.put(name, active);
                    }
                }
                catch (RuntimeException exception) {
                    plugin.getLogger().warn("Unable to apply backend registration reconciliation: {}",
                            exception.getMessage());
                }
                finally {
                    pendingMessageLimiter.release();
                }
            });
        }
        catch (RuntimeException exception) {
            pendingMessageLimiter.release();
            if (!closed) {
                plugin.getLogger().warn("Unable to queue backend registration reconciliation: {}",
                        exception.getMessage());
            }
        }
    }

    /**
     * Stops new work, waits for the subscriber and accepted queue work, then closes Redis.
     * Waiting remains bounded, but interruption does not cause the pool to close while
     * an already accepted task is still being given its graceful-shutdown window.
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
                plugin.getLogger().warn("Unable to unsubscribe Redis listener cleanly: {}",
                        exception.getMessage());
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
                plugin.getLogger().warn("Redis subscriber did not stop within the shutdown timeout");
            }
        }

        serverLifecycleExecutor.shutdown();
        boolean serverTasksTerminated = false;
        final long serverDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!serverTasksTerminated) {
            final long remaining = serverDeadline - System.nanoTime();
            if (remaining <= 0) break;
            try {
                serverTasksTerminated = serverLifecycleExecutor.awaitTermination(remaining, TimeUnit.NANOSECONDS);
            }
            catch (InterruptedException exception) {
                interrupted = true;
            }
        }
        if (!serverTasksTerminated) {
            plugin.getLogger().warn("Velocity server lifecycle queue did not drain; forcing executor shutdown");
            serverLifecycleExecutor.shutdownNow();
        }

        messageExecutor.shutdown();
        boolean terminated = false;
        // Give accepted session transitions time to complete their bounded Redis retries.
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!terminated) {
            final long remaining = deadline - System.nanoTime();
            if (remaining <= 0) break;
            try {
                terminated = messageExecutor.awaitTermination(remaining, TimeUnit.NANOSECONDS);
            }
            catch (InterruptedException exception) {
                interrupted = true;
            }
        }

        if (!terminated) {
            plugin.getLogger().warn("Redis message queue did not drain; forcing executor shutdown");
            final java.util.List<Runnable> abandonedTasks = messageExecutor.shutdownNow();
            if (!abandonedTasks.isEmpty()) {
                plugin.getLogger().warn("Abandoned {} queued Redis message tasks during shutdown",
                        abandonedTasks.size());
            }
            final long forcedDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            while (!terminated) {
                final long remaining = forcedDeadline - System.nanoTime();
                if (remaining <= 0) break;
                try {
                    terminated = messageExecutor.awaitTermination(remaining, TimeUnit.NANOSECONDS);
                }
                catch (InterruptedException exception) {
                    interrupted = true;
                    messageExecutor.shutdownNow();
                }
            }
            if (!terminated) {
                plugin.getLogger().warn("Redis message executor did not terminate before the pool closed");
            }
        }

        try {
            jedisPool.close();
        }
        finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
