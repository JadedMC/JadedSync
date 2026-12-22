/* This file is part of JadedSync, licensed under the MIT License. */
package net.jadedmc.jadedsync.api.player;

import net.jadedmc.jadedsync.JadedSyncBukkitPlugin;
import net.jadedmc.jadedsync.database.Redis;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Coordinates per-UUID persistence and fences every write with its backend session token. */
public final class PlayerPersistenceCoordinator {
    private final Executor executor;
    private final SessionWriter writer;
    private final BooleanSupplier enabled;
    private final Consumer<String> errorLogger;
    private final Map<UUID, PlayerState> states = new HashMap<>();

    public PlayerPersistenceCoordinator(@NotNull final JadedSyncBukkitPlugin plugin,
                                        @NotNull final Executor executor) {
        Objects.requireNonNull(plugin, "Plugin must not be null");
        this.executor = Objects.requireNonNull(executor, "Executor must not be null");
        this.writer = (playerId, token, json) -> {
            final Redis redis = plugin.getRedis();
            if (redis != null && redis.isSet()) redis.setPlayerDataIfSession(playerId, token, json);
        };
        this.enabled = plugin::isEnabled;
        this.errorLogger = message -> {
            if (plugin.isEnabled()) plugin.getLogger().warning(message);
        };
    }

    PlayerPersistenceCoordinator(@NotNull final Executor executor, @NotNull final SessionWriter writer,
                                 @NotNull final BooleanSupplier enabled,
                                 @NotNull final Consumer<String> errorLogger) {
        this.executor = Objects.requireNonNull(executor, "Executor must not be null");
        this.writer = Objects.requireNonNull(writer, "Writer must not be null");
        this.enabled = Objects.requireNonNull(enabled, "Enabled supplier must not be null");
        this.errorLogger = Objects.requireNonNull(errorLogger, "Error logger must not be null");
    }

    /** Queues a snapshot using the immutable token captured by this player object. */
    public void persist(@NotNull final UUID playerId, @NotNull final String sessionToken,
                        @NotNull final String json) {
        Objects.requireNonNull(playerId, "Player UUID must not be null");
        Objects.requireNonNull(json, "Player JSON must not be null");
        if (sessionToken == null || sessionToken.isBlank()) {
            errorLogger.accept("Skipping player data sync for " + playerId + ": no active session token");
            return;
        }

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
                executor.execute(() -> write(playerId, sessionToken, json, state, revision));
            }
            catch (RuntimeException exception) {
                state.revision = previousRevision;
                release(playerId, state);
                errorLogger.accept("Unable to queue player data sync for " + playerId + ": " + exception.getMessage());
            }
        }
    }

    private void write(final UUID playerId, final String sessionToken, final String json,
                       final PlayerState state, final long revision) {
        try {
            synchronized (state.writeLock) {
                synchronized (state.revisionLock) {
                    if (revision != state.revision) return;
                }
                if (enabled.getAsBoolean()) writer.write(playerId, sessionToken, json);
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
        if (state.pendingWrites == 0) states.remove(playerId, state);
    }

    @FunctionalInterface
    interface SessionWriter {
        void write(UUID playerId, String sessionToken, String json);
    }

    private static final class PlayerState {
        private final Object revisionLock = new Object();
        private final Object writeLock = new Object();
        private long revision;
        private int pendingWrites;
    }
}
