/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * Asynchronous access to network player snapshots.
 *
 * <p>Batch lookups preserve the first-occurrence order of requested UUIDs and
 * ignore duplicate UUIDs. Missing or malformed records are omitted.</p>
 */
public interface PlayerService {
    /**
     * Finds one player by UUID.
     * @param playerId UUID to look up.
     * @return A stage containing the snapshot, or {@link Optional#empty()} when no valid record exists.
     * @throws NullPointerException when {@code playerId} is null.
     */
    CompletionStage<Optional<PlayerSnapshot>> find(UUID playerId);

    /**
     * Finds one player by case-insensitive username.
     * @param name Username to look up.
     * @return A stage containing the snapshot, or {@link Optional#empty()} when no valid record exists.
     *         A null or blank name produces an exceptionally completed stage.
     */
    CompletionStage<Optional<PlayerSnapshot>> findByName(String name);

    /**
     * Finds multiple players in one asynchronous operation.
     * @param playerIds Requested player UUIDs; duplicates are ignored after their first occurrence.
     * @return Immutable snapshots in request order, omitting missing or malformed records.
     * @throws NullPointerException when the collection or any UUID in it is null.
     */
    CompletionStage<List<PlayerSnapshot>> findAll(Collection<UUID> playerIds);
}
