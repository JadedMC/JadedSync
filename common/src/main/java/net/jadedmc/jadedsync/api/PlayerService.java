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
    CompletionStage<Optional<PlayerSnapshot>> find(UUID playerId);

    CompletionStage<Optional<PlayerSnapshot>> findByName(String name);

    CompletionStage<List<PlayerSnapshot>> findAll(Collection<UUID> playerIds);
}
