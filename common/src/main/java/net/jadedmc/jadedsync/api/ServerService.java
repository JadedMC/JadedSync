/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/** Asynchronous access to backend server snapshots. */
public interface ServerService {
    Optional<ServerSnapshot> current();

    CompletionStage<Optional<ServerSnapshot>> find(String name);

    CompletionStage<List<ServerSnapshot>> findAll();

    /** Returns the latest cached network-wide online count. */
    int totalOnlinePlayers();
}
