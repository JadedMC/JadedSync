/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.protocol;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RecipientIdsTest {
    @Test
    void removesDuplicatesAndPreservesFirstOccurrenceOrder() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        List<UUID> result = RecipientIds.copyOf(List.of(first, second, first, second));

        assertEquals(List.of(first, second), result);
        assertThrows(UnsupportedOperationException.class, () -> result.add(UUID.randomUUID()));
    }

    @Test
    void acceptsEmptyRecipients() {
        assertEquals(List.of(), RecipientIds.copyOf(List.of()));
    }

    @Test
    void rejectsNullCollectionAndElements() {
        assertThrows(NullPointerException.class, () -> RecipientIds.copyOf(null));
        List<UUID> recipients = new ArrayList<>();
        recipients.add(null);
        assertThrows(NullPointerException.class, () -> RecipientIds.copyOf(recipients));
    }

    @Test
    void rejectsMoreThanProtocolMaximumBeforeDeduplication() {
        List<UUID> recipients = new ArrayList<>();
        UUID repeated = UUID.randomUUID();
        for (int i = 0; i <= RedisMessage.MAX_TARGET_UUIDS; i++) {
            recipients.add(repeated);
        }

        assertThrows(IllegalArgumentException.class, () -> RecipientIds.copyOf(recipients));
    }

    @Test
    void acceptsExactlyProtocolMaximum() {
        List<UUID> recipients = java.util.stream.IntStream.range(0, RedisMessage.MAX_TARGET_UUIDS)
                .mapToObj(ignored -> UUID.randomUUID())
                .toList();

        assertEquals(RedisMessage.MAX_TARGET_UUIDS, RecipientIds.copyOf(recipients).size());
    }
}
