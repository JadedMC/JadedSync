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

import com.velocitypowered.api.proxy.server.ServerInfo;
import net.jadedmc.jadedsync.JadedSyncVelocityPlugin;
import org.bson.Document;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.JedisPubSub;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Manages the Redis connection and proxy registration subscription.
 */
public class Redis implements AutoCloseable {
    private static final String INSTALL_SESSION_SCRIPT =
            "redis.call('SET', KEYS[1], ARGV[1]); " +
            "redis.call('SET', KEYS[2], ARGV[2]); " +
            "redis.call('PUBLISH', KEYS[3], ARGV[3]); return 1";
    private static final String DELETE_SESSION_SCRIPT =
            "if redis.call('GET', KEYS[1]) == ARGV[1] then " +
            "redis.call('DEL', KEYS[1]); redis.call('DEL', KEYS[2]); redis.call('DEL', KEYS[3]); return 1 " +
            "else return 0 end";
    private final JadedSyncVelocityPlugin plugin;
    private final JedisPool jedisPool;
    private final ExecutorService messageExecutor;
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
        // Bound connection establishment and socket reads during Redis outages.
        jedisPool = new JedisPool(config, host, port, 2_000, username, password, false);
        subscribe();
    }

    public JedisPool jedisPool() {
        return jedisPool;
    }

    public void publish(String channel, String message) {
        if (closed) return;
        try (Jedis publisher = jedisPool.getResource()) {
            publisher.publish(channel, message);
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
        if (closed) return;
        final String sessionKey = "jadedsync:sessions:" + playerId;
        final String backendKey = "jadedsync:session-backends:" + playerId;
        final String notification = RedisMessage.encode("player.session",
                new org.bson.Document("uuid", playerId.toString())
                        .append("token", token).append("backend", backend));
        try {
            messageExecutor.execute(() -> {
                if (closed) return;
                try (Jedis jedis = jedisPool.getResource()) {
                    jedis.eval(INSTALL_SESSION_SCRIPT,
                            java.util.List.of(sessionKey, backendKey, "jadedsync"),
                            java.util.List.of(token, backend, notification));
                }
                catch (RuntimeException exception) {
                    plugin.getLogger().warn("Unable to install player session for {}: {}",
                            playerId, exception.getMessage());
                }
            });
        }
        catch (RuntimeException exception) {
            if (!closed) plugin.getLogger().warn("Unable to queue player session for {}: {}",
                    playerId, exception.getMessage());
        }
    }

    /** Deletes the session and active player cache only if the supplied token is still current. */
    public void deletePlayerSessionAsync(final java.util.UUID playerId, final String token) {
        if (closed || token == null) return;
        try {
            messageExecutor.execute(() -> {
                if (closed) return;
                try (Jedis jedis = jedisPool.getResource()) {
                    jedis.eval(DELETE_SESSION_SCRIPT,
                            java.util.List.of("jadedsync:sessions:" + playerId,
                                    "jadedsync:session-backends:" + playerId,
                                    "jadedsync:players:" + playerId),
                            java.util.List.of(token));
                }
                catch (RuntimeException exception) {
                    plugin.getLogger().warn("Unable to clean up player session for {}: {}",
                            playerId, exception.getMessage());
                }
            });
        }
        catch (RuntimeException exception) {
            if (!closed) plugin.getLogger().warn("Unable to queue player session cleanup for {}: {}",
                    playerId, exception.getMessage());
        }
    }

    public void delAsync(String key) {
        if (closed) return;
        try {
            messageExecutor.execute(() -> del(key));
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
                        public void onMessage(String channel, String message) {
                            if (closed || message == null || message.isBlank()) return;
                            try {
                                messageExecutor.execute(() -> handleMessage(message));
                            }
                            catch (RuntimeException exception) {
                                if (!closed) {
                                    plugin.getLogger().warn("Dropping Redis message because the processing queue is full: {}",
                                            exception.getMessage());
                                }
                            }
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
            if (!envelope.type().equals("server.register") && !envelope.type().equals("server.unregister")) {
                return;
            }

            final Document payload = envelope.payload();
            final String name = payload.getString("name");
            final String address = payload.getString("address");
            final Integer port = payload.getInteger("port");
            if (name == null || name.isBlank() || address == null || address.isBlank()
                    || port == null || port < 1 || port > 65535) {
                plugin.getLogger().warn("Ignoring incomplete server lifecycle payload");
                return;
            }

            final ServerInfo server = new ServerInfo(name, new InetSocketAddress(address, port));
            plugin.getProxyServer().getScheduler().buildTask(plugin, () -> {
                if (closed) return;
                if (envelope.type().equals("server.register")) {
                    plugin.getProxyServer().registerServer(server);
                }
                else {
                    plugin.getProxyServer().unregisterServer(server);
                }
            }).schedule();
        }
        catch (IllegalArgumentException exception) {
            plugin.getLogger().warn("Ignoring invalid Redis message: {}", exception.getMessage());
        }
        catch (RuntimeException exception) {
            plugin.getLogger().warn("Unable to process Redis message: {}", exception.getMessage());
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;

        final JedisPubSub activeSubscription = subscription;
        if (activeSubscription != null) {
            activeSubscription.unsubscribe();
        }

        final Thread thread = subscriberThread;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(TimeUnit.SECONDS.toMillis(2));
            }
            catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }

        messageExecutor.shutdown();
        try {
            if (!messageExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                messageExecutor.shutdownNow();
            }
        }
        catch (InterruptedException exception) {
            messageExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        jedisPool.close();
    }
}
