/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/** Asynchronous access to network player snapshots. */
public interface PlayerService {
    /** Finds a player by UUID; null UUID is rejected synchronously. */
    CompletionStage<Optional<PlayerSnapshot>> find(UUID playerId);
    /** Finds a player by case-insensitive username; null or blank names fail the stage. */
    CompletionStage<Optional<PlayerSnapshot>> findByName(String name);
    /** Finds requested players, preserving first-occurrence order and omitting missing records. */
    CompletionStage<List<PlayerSnapshot>> findAll(Collection<UUID> playerIds);
}
