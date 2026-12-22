/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api.integration;

import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * Session-safe storage for integration-owned player and backend data.
 * Each integration owns one JSON-object field. Player writes are fenced by the
 * active proxy-issued session token so an old backend cannot mutate a new session.
 */
public interface IntegrationDataService {
    /** Stores JSON for one integration and active player session. */
    CompletionStage<Boolean> setPlayerData(UUID playerId, String integrationId, String json);
    /** Removes one integration's data for the active player session. */
    CompletionStage<Boolean> removePlayerData(UUID playerId, String integrationId);
    /** Stores JSON for one integration on a backend server. */
    CompletionStage<Void> setServerData(String serverName, String integrationId, String json);
    /** Removes one integration's data from a backend server. */
    CompletionStage<Void> removeServerData(String serverName, String integrationId);
}
