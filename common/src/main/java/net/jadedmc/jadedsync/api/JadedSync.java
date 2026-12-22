/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

/**
 * Platform-neutral entry point for the JadedSync API.
 *
 * <p>Platform modules provide the implementation. The API deliberately exposes
 * asynchronous operations and immutable snapshots, not Redis or platform types.
 * The owning plugin controls this object's lifecycle; integrations must stop
 * using it when that plugin shuts down.</p>
 */
public interface JadedSync {
    /** Returns the network player lookup service. */
    PlayerService players();

    /** Returns the backend discovery service. */
    ServerService servers();

    /** Returns the network messaging and transfer service. */
    MessagingService messaging();
}
