/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/** Asynchronous access to backend server snapshots. */
public interface ServerService {
    /**
     * Returns the current platform's server snapshot when it represents one
     * backend. On Paper this reads live Bukkit state and must be called on the
     * Paper primary thread; on Velocity it returns {@link Optional#empty()}.
     */
    Optional<ServerSnapshot> current();

    /**
     * Finds a backend by its configured name.
     * @param name Backend name; null or blank values produce an exceptionally completed stage.
     * @return A stage containing the snapshot, or empty when no valid record exists.
     */
    CompletionStage<Optional<ServerSnapshot>> find(String name);

    /**
     * Discovers all valid backend snapshots.
     * @return An immutable snapshot list. Results are best-effort and have no guaranteed ordering.
     */
    CompletionStage<List<ServerSnapshot>> findAll();

    /**
     * Returns the current platform's online-player count. Paper reports the
     * latest cached network-wide monitor count; Velocity reports the live
     * number of players connected to that proxy.
     */
    int totalOnlinePlayers();
}
