/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api.integration;

import java.util.Objects;

/** Immutable message envelope passed to the platform integration publisher. */
public record IntegrationMessage(String integrationId, String message) {
    public IntegrationMessage {
        Objects.requireNonNull(integrationId, "integrationId");
        Objects.requireNonNull(message, "message");
    }
}
