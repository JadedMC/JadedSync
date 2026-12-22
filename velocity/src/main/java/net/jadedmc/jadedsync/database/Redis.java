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

import com.velocitypowered.api.proxy.server.ServerInfo;
import net.jadedmc.jadedsync.JadedSyncVelocityPlugin;
import org.bson.Document;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.JedisPubSub;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Manages the Redis connection and proxy registration subscription.
 */
public class Redis implements AutoCloseable {
    private final JadedSyncVelocityPlugin plugin;
    private final JedisPool jedisPool;
    private final ExecutorService messageExecutor;
    private volatile JedisPubSub subscription;
    private volatile Thread subscriberThread;
    private volatile boolean closed;

    public Redis(final JadedSyncVelocityPlugin plugin) {
        this.plugin = plugin;
        this.messageExecutor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "JadedSync-Redis-Messages");
            thread.setDaemon(true);
            return thread;
        });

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
        jedisPool = new JedisPool(config, host, port, username, password);
        subscribe();
    }

    public JedisPool jedisPool() {
        return jedisPool;
    }

    public void publish(String channel, String message) {
        try (Jedis publisher = jedisPool.getResource()) {
            publisher.publish(channel, message);
        }
    }

    public void set(String key, String value) {
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.set(key, value);
        }
    }

    public void sadd(String key, String value) {
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.sadd(key, value);
        }
    }

    public void del(String key) {
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.del(key);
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
                            catch (RuntimeException ignored) {
                                // The executor is shutting down; no more messages should be handled.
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

            final String backendName = envelope.payload().getString("name");
            if (backendName == null || backendName.isBlank()) {
                plugin.getLogger().warn("Ignoring server lifecycle message without a backend name");
                return;
            }

            // Never issue commands on the subscribed connection. Fetch metadata from
            // the pool on this worker, then touch Velocity only on its scheduler.
            final String json;
            try (Jedis jedis = jedisPool.getResource()) {
                json = jedis.get("jadedsync:servers:backend:" + backendName);
            }
            if (json == null) {
                plugin.getLogger().warn("No Redis metadata found for backend '{}'", backendName);
                return;
            }

            final Document instance = Document.parse(json);
            final String name = instance.getString("serverName");
            final String address = instance.getString("address");
            final Integer port = instance.getInteger("port");
            if (name == null || address == null || port == null || port < 1 || port > 65535) {
                plugin.getLogger().warn("Ignoring incomplete backend metadata for '{}'", backendName);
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
