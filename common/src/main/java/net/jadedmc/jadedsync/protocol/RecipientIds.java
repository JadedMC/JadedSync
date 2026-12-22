/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.protocol;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Shared validation and normalization for API recipient collections.
 *
 * <p>The input is limited before deduplication to keep caller-controlled work
 * bounded. Duplicate UUIDs are removed while preserving first occurrence order.</p>
 */
public final class RecipientIds {
    private RecipientIds() {
    }

    /**
     * Copies, validates, and deduplicates a recipient collection.
     *
     * @param recipients requested recipient UUIDs
     * @return immutable, unique UUIDs in first-occurrence order
     * @throws NullPointerException when the collection or an element is null
     * @throws IllegalArgumentException when more than the protocol maximum is supplied
     */
    public static List<UUID> copyOf(final Collection<UUID> recipients) {
        Objects.requireNonNull(recipients, "recipients");
        if (recipients.size() > RedisMessage.MAX_TARGET_UUIDS) {
            throw new IllegalArgumentException("At most " + RedisMessage.MAX_TARGET_UUIDS + " recipients are supported");
        }
        return List.copyOf(new LinkedHashSet<>(recipients));
    }
}
