/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

import java.util.Collection;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/** Network messaging and player-transfer operations. */
public interface MessagingService {
    /** Publishes a message. Null inputs and more than 1,000 recipients are rejected synchronously. */
    CompletionStage<Void> sendMessage(Collection<UUID> recipients, String message);
    /** Requests player transfers. A null or blank destination returns a failed stage. */
    CompletionStage<Void> connect(Collection<UUID> players, String serverName);
}
