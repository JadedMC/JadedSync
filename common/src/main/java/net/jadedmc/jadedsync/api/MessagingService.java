/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

import java.util.Collection;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * Network messaging and player-transfer operations.
 *
 * <p>Successful completion confirms that Redis accepted the publish operation;
 * it does not confirm delivery to recipients or completion of a transfer.
 * Empty recipient collections are successful no-ops. Each operation supports
 * at most 1,000 recipient UUIDs.</p>
 */
public interface MessagingService {
    /**
     * Publishes a message for the specified network players.
     * @param recipients Target player UUIDs.
     * @param message Message content; must not be null.
     * @return A stage completed after publishing, or exceptionally when executor
     *         submission, Redis access, or publishing fails.
     * @throws NullPointerException when recipients, an element, or message is null.
     * @throws IllegalArgumentException when more than 1,000 recipients are supplied.
     */
    CompletionStage<Void> sendMessage(Collection<UUID> recipients, String message);

    /**
     * Requests that the specified network players connect to a backend.
     * @param players Target player UUIDs.
     * @param serverName Destination backend name; must not be blank.
     * @return A stage completed after publishing, or exceptionally when the
     *         destination is null or blank, executor submission, Redis access,
     *         or publishing fails.
     * @throws NullPointerException when players or an element is null.
     * @throws IllegalArgumentException when more than 1,000 players are supplied.
     */
    CompletionStage<Void> connect(Collection<UUID> players, String serverName);
}
