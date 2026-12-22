/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

/**
 * Platform-neutral entry point for the JadedSync API.
 *
 * <p>Platform modules provide the implementation. The API deliberately exposes
 * asynchronous operations and immutable snapshots, not Redis or platform types.</p>
 */
public interface JadedSync {
    PlayerService players();

    ServerService servers();

    MessagingService messaging();
}
