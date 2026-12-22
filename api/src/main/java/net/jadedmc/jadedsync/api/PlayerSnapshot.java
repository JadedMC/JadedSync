/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Immutable, platform-independent view of a network player. */
public record PlayerSnapshot(UUID uniqueId, String name, String skin, Instant joinedAt,
                             String server, Map<String, String> integrationData) {
    public PlayerSnapshot {
        Objects.requireNonNull(uniqueId, "uniqueId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(joinedAt, "joinedAt");
        if (name.isBlank()) throw new IllegalArgumentException("name must not be blank");
        skin = Objects.requireNonNullElse(skin, "");
        server = Objects.requireNonNullElse(server, "");
        integrationData = Map.copyOf(Objects.requireNonNull(integrationData, "integrationData"));
    }
}
