/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.protocol;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PendingPlayerJoinsTest {
    @Test
    void newerJoinSupersedesEarlierJoin() {
        final PendingPlayerJoins joins = new PendingPlayerJoins();
        final UUID playerId = UUID.randomUUID();

        final Object first = joins.begin(playerId);
        final Object second = joins.begin(playerId);

        assertNotSame(first, second);
        assertFalse(joins.isCurrent(playerId, first));
        assertTrue(joins.isCurrent(playerId, second));
        assertFalse(joins.complete(playerId, first));
        assertTrue(joins.isCurrent(playerId, second));
    }

    @Test
    void disconnectInvalidatesPendingJoin() {
        final PendingPlayerJoins joins = new PendingPlayerJoins();
        final UUID playerId = UUID.randomUUID();
        final Object token = joins.begin(playerId);

        joins.invalidate(playerId);

        assertFalse(joins.isCurrent(playerId, token));
        assertFalse(joins.complete(playerId, token));
        assertEquals(0, joins.size());
    }

    @Test
    void completionRemovesOnlyItsOwnJoinAttempt() {
        final PendingPlayerJoins joins = new PendingPlayerJoins();
        final UUID playerId = UUID.randomUUID();
        final Object first = joins.begin(playerId);

        assertTrue(joins.complete(playerId, first));
        assertNull(joins.current(playerId));
        assertFalse(joins.complete(playerId, first));
    }

    @Test
    void differentPlayersHaveIndependentJoinAttempts() {
        final PendingPlayerJoins joins = new PendingPlayerJoins();
        final UUID firstPlayer = UUID.randomUUID();
        final UUID secondPlayer = UUID.randomUUID();
        final Object first = joins.begin(firstPlayer);
        final Object second = joins.begin(secondPlayer);

        assertTrue(joins.complete(firstPlayer, first));
        assertTrue(joins.isCurrent(secondPlayer, second));
        assertEquals(1, joins.size());
    }
}
