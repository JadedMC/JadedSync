/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

import java.util.Collection;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/** Network messaging and player-transfer operations. */
public interface MessagingService {
    CompletionStage<Void> sendMessage(Collection<UUID> recipients, String message);

    CompletionStage<Void> connect(Collection<UUID> players, String serverName);
}
