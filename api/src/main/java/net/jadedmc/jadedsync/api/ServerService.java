/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/** Asynchronous access to backend server snapshots. */
public interface ServerService {
    /** Paper live state (primary thread only); empty on Velocity. */
    Optional<ServerSnapshot> current();
    /** Finds a backend by name; null or blank names fail the stage. */
    CompletionStage<Optional<ServerSnapshot>> find(String name);
    /** Discovers valid backends in an immutable, best-effort list. */
    CompletionStage<List<ServerSnapshot>> findAll();
    /** Paper cached network count; Velocity live proxy count. */
    int totalOnlinePlayers();
}
