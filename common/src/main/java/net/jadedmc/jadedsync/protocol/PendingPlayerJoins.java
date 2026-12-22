/*
 * This file is part of JadedSync, licensed under the MIT License.
 *
 * Copyright (c) JadedMC
 * Copyright (c) contributors
 */
package net.jadedmc.jadedsync.protocol;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks the current in-flight join attempt for each player.
 *
 * Tokens are compared by identity: a delayed completion from an earlier
 * connection cannot complete or remove a later join for the same UUID.
 */
public final class PendingPlayerJoins {
    private final ConcurrentHashMap<UUID, Object> pending = new ConcurrentHashMap<>();

    /** Starts a new join attempt, superseding any earlier attempt for the UUID. */
    public Object begin(UUID playerId) {
        return pending.compute(Objects.requireNonNull(playerId, "Player UUID must not be null"),
                (ignored, previous) -> new Object());
    }

    /** Returns the current join token, or null when no join is pending. */
    public Object current(UUID playerId) {
        return pending.get(Objects.requireNonNull(playerId, "Player UUID must not be null"));
    }

    /** Checks whether the supplied token still identifies the current join attempt. */
    public boolean isCurrent(UUID playerId, Object token) {
        return token != null && pending.get(Objects.requireNonNull(playerId,
                "Player UUID must not be null")) == token;
    }

    /** Completes a join only if its token still identifies the current attempt. */
    public boolean complete(UUID playerId, Object token) {
        return token != null && pending.remove(Objects.requireNonNull(playerId,
                "Player UUID must not be null"), token);
    }

    /** Invalidates whichever join attempt is currently pending for the UUID. */
    public void invalidate(UUID playerId) {
        pending.remove(Objects.requireNonNull(playerId, "Player UUID must not be null"));
    }

    /** Returns the number of currently pending join attempts. */
    public int size() {
        return pending.size();
    }
}
