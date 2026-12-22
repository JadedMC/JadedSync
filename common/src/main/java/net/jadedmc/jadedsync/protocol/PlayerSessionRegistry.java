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
 * Tracks the proxy connection object that owns each player's active session token.
 * Disconnect cleanup succeeds only for the exact connection object that registered it.
 */
public final class PlayerSessionRegistry {
    private final ConcurrentHashMap<UUID, Session> sessions = new ConcurrentHashMap<>();

    /** Registers or replaces the active session for a player UUID. */
    public void register(UUID playerId, Object connection, String token) {
        sessions.put(Objects.requireNonNull(playerId, "Player UUID must not be null"),
                new Session(Objects.requireNonNull(connection, "Connection must not be null"),
                        requireToken(token)));
    }

    /**
     * Removes and returns the token only when the exact connection object still owns the session.
     * Returns null for stale disconnect events or players without a registered session.
     */
    public String remove(UUID playerId, Object connection) {
        Objects.requireNonNull(playerId, "Player UUID must not be null");
        Objects.requireNonNull(connection, "Connection must not be null");
        final Session session = sessions.get(playerId);
        if (session == null || session.connection() != connection) {
            return null;
        }
        return sessions.remove(playerId, session) ? session.token() : null;
    }

    /** Returns the currently registered token, or null when no session is registered. */
    public String token(UUID playerId) {
        final Session session = sessions.get(Objects.requireNonNull(playerId, "Player UUID must not be null"));
        return session == null ? null : session.token();
    }

    /** Returns the number of active registry entries. */
    public int size() {
        return sessions.size();
    }

    private static String requireToken(String token) {
        Objects.requireNonNull(token, "Session token must not be null");
        if (token.isBlank()) {
            throw new IllegalArgumentException("Session token must not be blank");
        }
        return token;
    }

    private record Session(Object connection, String token) {
    }
}
