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
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT.
 */
package net.jadedmc.jadedsync.api.server;

import net.jadedmc.jadedsync.JadedSyncBukkitPlugin;
import net.jadedmc.jadedsync.protocol.RedisMessage;
import org.bson.Document;
import org.jetbrains.annotations.NotNull;
import org.bukkit.scheduler.BukkitTask;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Monitors registered instances and provides methods for working with them.
 */
public class InstanceMonitor implements AutoCloseable {
    private static final String INSTANCE_KEY_PATTERN = "jadedsync:servers:backend:*";
    private static final int INSTANCE_READ_BATCH_SIZE = 256;

    private final JadedSyncBukkitPlugin plugin;
    private final CurrentInstance currentInstance;
    private final ExecutorService executor;
    private final List<BukkitTask> scheduledTasks = new ArrayList<>();
    private final AtomicInteger playerCount = new AtomicInteger();
    private volatile boolean closed;

    public InstanceMonitor(@NotNull final JadedSyncBukkitPlugin plugin) {
        this.plugin = plugin;
        this.currentInstance = new CurrentInstance(plugin);
        // Bound queued Redis scans so repeated API requests cannot grow memory
        // without limit while Redis is slow or unavailable.
        this.executor = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(128), runnable -> {
                    final Thread thread = new Thread(runnable, "JadedSync-InstanceMonitor");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());

        scheduledTasks.add(plugin.getServer().getScheduler().runTaskTimer(
                plugin, currentInstance::heartbeat, 0L, 5L * 20L));
        scheduledTasks.add(plugin.getServer().getScheduler().runTaskLater(
                plugin, () -> plugin.getRedis().publishAsync("jadedsync",
                        RedisMessage.encode("server.register", new Document("name", currentInstance.getName())
                                .append("address", currentInstance.getAddress())
                                .append("port", currentInstance.getPort()))), 20L));
        scheduledTasks.add(plugin.getServer().getScheduler().runTaskTimer(
                plugin, this::refreshPlayerCount, 0L, 30L * 20L));
    }

    public void closeInstance(@NotNull final ServerInstance instance) {
        plugin.getRedis().publishAsync("jadedsync",
                RedisMessage.encode("instance.status", new Document("status", InstanceStatus.CLOSED.name())
                        .append("name", instance.getName())));
    }

    public Collection<ServerInstance> fromTag(@NotNull final String tag) {
        return fromTags(Collections.singletonList(tag));
    }

    public CompletableFuture<Collection<ServerInstance>> fromTagAsync(@NotNull final String tag) {
        return submitAsync(() -> fromTag(tag));
    }

    public Collection<ServerInstance> fromTags(@NotNull final Collection<String> tags) {
        final Collection<ServerInstance> instances = new HashSet<>();
        for (final ServerInstance instance : getInstances()) {
            for (final String tag : tags) {
                if (instance.hasTag(tag)) {
                    instances.add(instance);
                    break;
                }
            }
        }
        return instances;
    }

    public CompletableFuture<Collection<ServerInstance>> fromTagsAsync(@NotNull final Collection<String> tags) {
        final List<String> tagSnapshot = List.copyOf(tags);
        return submitAsync(() -> fromTags(tagSnapshot));
    }

    public CurrentInstance getCurrentInstance() {
        return currentInstance;
    }

    public ServerInstance getInstance(@NotNull final String name) {
        if (!plugin.getRedis().isSet()) {
            return null;
        }
        final String json = plugin.getRedis().get("jadedsync:servers:backend:" + name);
        return json == null ? null : new ServerInstance(json);
    }

    public CompletableFuture<ServerInstance> getInstanceAsync(@NotNull final String name) {
        return submitAsync(() -> getInstance(name));
    }

    /**
     * Retrieves registered instances using incremental SCAN rather than Redis KEYS.
     * This avoids a potentially blocking full keyspace traversal on the Redis server.
     */
    public Collection<ServerInstance> getInstances() {
        if (!plugin.getRedis().isSet()) {
            return List.of();
        }

        // Discover keys with SCAN, then fetch values in bounded MGET batches rather
        // than issuing one Redis GET round trip for every registered backend.
        final List<String> keys = new ArrayList<>(plugin.getRedis().keys(INSTANCE_KEY_PATTERN));
        final Collection<ServerInstance> instances = new HashSet<>();
        for (int offset = 0; offset < keys.size(); offset += INSTANCE_READ_BATCH_SIZE) {
            final List<String> batch = keys.subList(offset,
                    Math.min(offset + INSTANCE_READ_BATCH_SIZE, keys.size()));
            for (final Map.Entry<String, String> entry : plugin.getRedis().getMany(batch).entrySet()) {
                try {
                    instances.add(new ServerInstance(entry.getValue()));
                }
                catch (RuntimeException exception) {
                    plugin.getLogger().warning("Ignoring invalid server metadata at Redis key "
                            + entry.getKey() + ": " + exception.getMessage());
                }
            }
        }
        return instances;
    }

    public CompletableFuture<Collection<ServerInstance>> getInstancesAsync() {
        return submitAsync(this::getInstances);
    }

    /**
     * Refreshes the cached player count without allowing a saturated or closed
     * executor to throw out of the Paper scheduler callback.
     */
    private void refreshPlayerCount() {
        if (closed) {
            return;
        }

        getInstancesAsync().whenComplete((instances, exception) -> {
            if (exception != null) {
                if (!closed) {
                    plugin.getLogger().warning("Unable to refresh aggregate player count: "
                            + exception.getMessage());
                }
                return;
            }

            if (!closed) {
                playerCount.set(instances.stream().mapToInt(ServerInstance::getOnline).sum());
            }
        });
    }

    /**
     * Submits API work while consistently reporting executor saturation or
     * shutdown through the returned future rather than throwing synchronously.
     */
    private <T> CompletableFuture<T> submitAsync(@NotNull final Supplier<T> task) {
        try {
            return CompletableFuture.supplyAsync(task, executor);
        }
        catch (java.util.concurrent.RejectedExecutionException exception) {
            return CompletableFuture.failedFuture(exception);
        }
    }

    public int getPlayerCount() {
        return playerCount.get();
    }

    public void openInstance(@NotNull final ServerInstance instance) {
        plugin.getRedis().publishAsync("jadedsync",
                RedisMessage.encode("instance.status", new Document("status", InstanceStatus.ONLINE.name())
                        .append("name", instance.getName())));
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        scheduledTasks.forEach(BukkitTask::cancel);
        executor.shutdown();
        try {
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        }
        catch (InterruptedException exception) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
