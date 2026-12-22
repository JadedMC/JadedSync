/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.protocol;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PlayerSessionRegistryTest {
    @Test
    void staleDisconnectCannotRemoveReconnectedSession() {
        final PlayerSessionRegistry sessions = new PlayerSessionRegistry();
        final UUID playerId = UUID.randomUUID();
        final Object oldConnection = new Object();
        final Object newConnection = new Object();

        sessions.register(playerId, oldConnection, "old-token");
        sessions.register(playerId, newConnection, "new-token");

        assertNull(sessions.remove(playerId, oldConnection));
        assertEquals("new-token", sessions.token(playerId));
        assertEquals(1, sessions.size());
    }

    @Test
    void staleDisconnectRacingWithReconnectCannotRemoveNewSession() throws InterruptedException {
        for (int iteration = 0; iteration < 100; iteration++) {
            final PlayerSessionRegistry sessions = new PlayerSessionRegistry();
            final UUID playerId = UUID.randomUUID();
            final Object oldConnection = new Object();
            final Object newConnection = new Object();
            final CountDownLatch ready = new CountDownLatch(2);
            final CountDownLatch start = new CountDownLatch(1);
            final AtomicReference<String> removedToken = new AtomicReference<>();

            sessions.register(playerId, oldConnection, "old-token");
            final Thread disconnect = new Thread(() -> {
                ready.countDown();
                await(start);
                removedToken.set(sessions.remove(playerId, oldConnection));
            });
            final Thread reconnect = new Thread(() -> {
                ready.countDown();
                await(start);
                sessions.register(playerId, newConnection, "new-token");
            });

            disconnect.start();
            reconnect.start();
            assertTrue(ready.await(1, TimeUnit.SECONDS));
            start.countDown();
            disconnect.join(1_000);
            reconnect.join(1_000);

            assertFalse(disconnect.isAlive());
            assertFalse(reconnect.isAlive());
            assertTrue(removedToken.get() == null || removedToken.get().equals("old-token"));
            assertEquals("new-token", sessions.token(playerId));
            assertEquals(1, sessions.size());
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        }
        catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while coordinating session race test", exception);
        }
    }

    @Test
    void currentConnectionCanRemoveItsSession() {
        final PlayerSessionRegistry sessions = new PlayerSessionRegistry();
        final UUID playerId = UUID.randomUUID();
        final Object connection = new Object();
        sessions.register(playerId, connection, "token");

        assertEquals("token", sessions.remove(playerId, connection));
        assertNull(sessions.token(playerId));
        assertEquals(0, sessions.size());
    }

    @Test
    void tokenRotationKeepsOnlyLatestTokenForSameConnection() {
        final PlayerSessionRegistry sessions = new PlayerSessionRegistry();
        final UUID playerId = UUID.randomUUID();
        final Object connection = new Object();
        sessions.register(playerId, connection, "first");
        sessions.register(playerId, connection, "second");

        assertEquals("second", sessions.token(playerId));
        assertEquals("second", sessions.remove(playerId, connection));
    }

    @Test
    void differentPlayersHaveIndependentSessions() {
        final PlayerSessionRegistry sessions = new PlayerSessionRegistry();
        final UUID firstId = UUID.randomUUID();
        final UUID secondId = UUID.randomUUID();
        final Object firstConnection = new Object();
        final Object secondConnection = new Object();
        sessions.register(firstId, firstConnection, "first");
        sessions.register(secondId, secondConnection, "second");

        assertEquals("first", sessions.remove(firstId, firstConnection));
        assertEquals("second", sessions.token(secondId));
        assertEquals(1, sessions.size());
    }

    @Test
    void blankTokenIsRejected() {
        final PlayerSessionRegistry sessions = new PlayerSessionRegistry();
        assertThrows(IllegalArgumentException.class,
                () -> sessions.register(UUID.randomUUID(), new Object(), " "));
    }
}
