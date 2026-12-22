/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Immutable, platform-independent view of a backend server. */
public record ServerSnapshot(String name, String address, int port, ServerStatus status,
        int capacity, int onlinePlayers, Instant startedAt, Instant lastHeartbeat,
        String version, List<UUID> players, List<String> tags, Map<String, String> integrationData) {
    public ServerSnapshot {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(address, "address");
        if (name.isBlank() || address.isBlank()) throw new IllegalArgumentException("name and address must not be blank");
        if (port < 1 || port > 65_535) throw new IllegalArgumentException("port must be between 1 and 65535");
        status = Objects.requireNonNullElse(status, ServerStatus.UNKNOWN);
        Objects.requireNonNull(startedAt, "startedAt");
        Objects.requireNonNull(lastHeartbeat, "lastHeartbeat");
        if (capacity < 0 || onlinePlayers < 0) throw new IllegalArgumentException("capacity and onlinePlayers must not be negative");
        version = Objects.requireNonNullElse(version, "");
        players = List.copyOf(Objects.requireNonNull(players, "players"));
        tags = List.copyOf(Objects.requireNonNull(tags, "tags"));
        integrationData = Map.copyOf(Objects.requireNonNull(integrationData, "integrationData"));
    }
    public int openSlots() { return Math.max(0, capacity - onlinePlayers); }
}
