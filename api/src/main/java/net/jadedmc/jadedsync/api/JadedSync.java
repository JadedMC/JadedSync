/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

import net.jadedmc.jadedsync.api.integration.IntegrationService;
import net.jadedmc.jadedsync.api.integration.IntegrationDataService;

/** Platform-neutral entry point for the JadedSync API. */
public interface JadedSync {
    /** Returns the network player lookup service. */
    PlayerService players();
    /** Returns the backend discovery service. */
    ServerService servers();
    /** Returns the network messaging and transfer service. */
    MessagingService messaging();
    /** Registration and cross-platform messaging for integrations. */
    IntegrationService integrations();
    /** Atomic per-integration player and backend data storage. */
    IntegrationDataService integrationData();
}
