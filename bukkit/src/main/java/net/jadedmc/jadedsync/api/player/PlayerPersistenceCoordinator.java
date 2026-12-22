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
package net.jadedmc.jadedsync.api.player;

import net.jadedmc.jadedsync.JadedSyncBukkitPlugin;
import net.jadedmc.jadedsync.database.Redis;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Coordinates persistence revisions across every player object representing the same UUID.
 *
 * Per-player state is retained only while writes are pending. A separate write lock keeps
 * Redis writes ordered without making callers wait for an in-flight network operation.
 */
public final class PlayerPersistenceCoordinator {
    private final Executor executor;
    private final BiConsumer<UUID, String> writer;
    private final BooleanSupplier enabled;
    private final Consumer<String> errorLogger;
    private final Map<UUID, PlayerState> states = new HashMap<>();

    public PlayerPersistenceCoordinator(@NotNull final JadedSyncBukkitPlugin plugin,
                                        @NotNull final Executor executor) {
        Objects.requireNonNull(plugin, "Plugin must not be null");
        this.executor = Objects.requireNonNull(executor, "Executor must not be null");
        this.writer = (playerId, json) -> {
            final Redis redis = plugin.getRedis();
            if (redis != null && redis.isSet()) {
                redis.set("jadedsync:players:" + playerId, json);
            }
        };
        this.enabled = plugin::isEnabled;
        this.errorLogger = message -> {
            if (plugin.isEnabled()) {
                plugin.getLogger().warning(message);
            }
        };
    }

    /**
     * Injectable constructor for deterministic concurrency tests.
     */
    PlayerPersistenceCoordinator(@NotNull final Executor executor,
                                 @NotNull final BiConsumer<UUID, String> writer,
                                 @NotNull final BooleanSupplier enabled,
                                 @NotNull final Consumer<String> errorLogger) {
        this.executor = Objects.requireNonNull(executor, "Executor must not be null");
        this.writer = Objects.requireNonNull(writer, "Writer must not be null");
        this.enabled = Objects.requireNonNull(enabled, "Enabled supplier must not be null");
        this.errorLogger = Objects.requireNonNull(errorLogger, "Error logger must not be null");
    }

    /**
     * Queues the latest snapshot for a player.
     *
     * @param playerId Player UUID.
     * @param json Serialized player snapshot.
     */
    public void persist(@NotNull final UUID playerId, @NotNull final String json) {
        Objects.requireNonNull(playerId, "Player UUID must not be null");
        Objects.requireNonNull(json, "Player JSON must not be null");

        final PlayerState state;
        synchronized (this) {
            state = states.computeIfAbsent(playerId, ignored -> new PlayerState());
            state.pendingWrites++;
        }

        synchronized (state.revisionLock) {
            final long previousRevision = state.revision;
            final long revision = previousRevision + 1;
            state.revision = revision;

            try {
                executor.execute(() -> write(playerId, json, state, revision));
            }
            catch (RuntimeException exception) {
                state.revision = previousRevision;
                release(playerId, state);
                errorLogger.accept("Unable to queue player data sync for " + playerId + ": "
                        + exception.getMessage());
            }
        }
    }

    private void write(final UUID playerId, final String json, final PlayerState state, final long revision) {
        try {
            synchronized (state.writeLock) {
                synchronized (state.revisionLock) {
                    if (revision != state.revision) {
                        return;
                    }
                }

                if (enabled.getAsBoolean()) {
                    writer.accept(playerId, json);
                }
            }
        }
        catch (RuntimeException exception) {
            errorLogger.accept("Unable to persist player data for " + playerId + ": " + exception.getMessage());
        }
        finally {
            release(playerId, state);
        }
    }

    private synchronized void release(final UUID playerId, final PlayerState state) {
        state.pendingWrites--;
        if (state.pendingWrites == 0) {
            states.remove(playerId, state);
        }
    }

    private static final class PlayerState {
        private final Object revisionLock = new Object();
        private final Object writeLock = new Object();
        private long revision;
        // Guarded by the coordinator monitor.
        private int pendingWrites;
    }
}
