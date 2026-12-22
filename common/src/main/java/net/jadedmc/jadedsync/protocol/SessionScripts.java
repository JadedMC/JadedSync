/*
 * This file is part of JadedSync, licensed under the MIT License.
 *
 * Copyright (c) JadedMC
 * Copyright (c) contributors
 */
package net.jadedmc.jadedsync.protocol;

/**
 * Redis Lua scripts used to fence player-session transitions and persistence.
 *
 * Keeping these scripts in the shared module lets integration tests execute the
 * exact production scripts against a real Redis server.
 */
public final class SessionScripts {
    private SessionScripts() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** Installs the active token and backend before publishing the session notification. */
    public static final String INSTALL =
            "redis.call('SET', KEYS[1], ARGV[1]); " +
            "redis.call('SET', KEYS[2], ARGV[2]); " +
            "redis.call('PUBLISH', KEYS[3], ARGV[3]); return 1";

    /** Removes session and player data only when the supplied token is still active. */
    public static final String DELETE_IF_ACTIVE =
            "if redis.call('GET', KEYS[1]) == ARGV[1] then " +
            "redis.call('DEL', KEYS[1]); redis.call('DEL', KEYS[2]); redis.call('DEL', KEYS[3]); redis.call('DEL', KEYS[4]); return 1 " +
            "else return 0 end";

    /** Writes one integration field only while the player session token is current. */
    public static final String SET_PLAYER_INTEGRATION_IF_ACTIVE =
            "if redis.call('GET', KEYS[1]) == ARGV[1] then " +
            "redis.call('HSET', KEYS[2], ARGV[2], ARGV[3]); return 1 else return 0 end";

    /** Removes one integration field only while the player session token is current. */
    public static final String DELETE_PLAYER_INTEGRATION_IF_ACTIVE =
            "if redis.call('GET', KEYS[1]) == ARGV[1] then " +
            "redis.call('HDEL', KEYS[2], ARGV[2]); return 1 else return 0 end";

    /** Writes a player snapshot only while its proxy-issued session token is current. */
    public static final String SET_PLAYER_IF_ACTIVE =
            "if redis.call('GET', KEYS[1]) == ARGV[1] then " +
            "redis.call('SET', KEYS[2], ARGV[2]); return 1 else return 0 end";
}
