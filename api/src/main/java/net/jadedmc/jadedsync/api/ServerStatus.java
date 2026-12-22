/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

import java.util.Locale;

/** Normalized lifecycle and health state for a backend server. */
public enum ServerStatus {
    ONLINE,
    FULL,
    UNRESPONSIVE,
    CLOSED,
    MAINTENANCE,
    UNKNOWN;

    /**
     * Parses a stored status without allowing an unrecognized value to leak
     * into the public API.
     *
     * @param value stored status; may be null
     * @return the matching status, or {@link #UNKNOWN}
     */
    public static ServerStatus from(final String value) {
        if (value == null || value.isBlank()) return UNKNOWN;
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        }
        catch (IllegalArgumentException ignored) {
            return UNKNOWN;
        }
    }
}
