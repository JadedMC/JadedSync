/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api.integration;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/** Registration and cross-platform messaging for JadedSync integrations. */
public interface IntegrationService {
    /** Registers an integration; duplicate identifiers are rejected. */
    void register(NetworkIntegration integration);

    /** Removes the integration with this identifier, returning whether it existed. */
    boolean unregister(String integrationId);

    /** Finds a registered integration by its case-sensitive identifier. */
    Optional<NetworkIntegration> find(String integrationId);

    /** Returns an immutable snapshot of the currently registered integrations. */
    List<NetworkIntegration> all();

    /**
     * Publishes a message for a registered integration through Redis.
     * Completion means Redis accepted the publish, not that another platform
     * received or processed it.
     */
    CompletionStage<Void> publish(String integrationId, String message);
}
