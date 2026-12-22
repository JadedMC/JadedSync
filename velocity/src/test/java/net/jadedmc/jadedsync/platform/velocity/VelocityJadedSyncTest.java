/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.platform.velocity;

import net.jadedmc.jadedsync.JadedSyncVelocityPlugin;
import net.jadedmc.jadedsync.api.PlayerSnapshot;
import net.jadedmc.jadedsync.api.ServerSnapshot;
import net.jadedmc.jadedsync.api.ServerStatus;
import net.jadedmc.jadedsync.database.Redis;
import net.jadedmc.jadedsync.protocol.RedisMessage;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class VelocityJadedSyncTest {
    private JadedSyncVelocityPlugin plugin;
    private Redis redis;
    private JedisPool pool;
    private Jedis jedis;
    private VelocityJadedSync api;

    @BeforeEach
    void setUp() {
        plugin = mock(JadedSyncVelocityPlugin.class);
        redis = mock(Redis.class);
        pool = mock(JedisPool.class);
        jedis = mock(Jedis.class);
        when(plugin.getRedis()).thenReturn(redis);
        when(redis.isClosed()).thenReturn(false);
        when(redis.jedisPool()).thenReturn(pool);
        when(pool.getResource()).thenReturn(jedis);
        api = new VelocityJadedSync(plugin);
    }

    @AfterEach
    void tearDown() {
        api.close();
    }

    @Test
    void findReturnsEmptyWhenRedisKeyIsMissing() {
        UUID playerId = UUID.randomUUID();
        when(jedis.get("jadedsync:players:" + playerId)).thenReturn(null);

        assertEquals(Optional.empty(), api.players().find(playerId).toCompletableFuture().join());
        verify(jedis).close();
    }

    @Test
    void findPropagatesMalformedPlayerRecords() {
        UUID playerId = UUID.randomUUID();
        when(jedis.get("jadedsync:players:" + playerId)).thenReturn("{not-json");

        assertThrows(CompletionException.class,
                () -> api.players().find(playerId).toCompletableFuture().join());
    }


    @Test
    void proxyHasNoSingleCurrentBackend() {
        assertEquals(Optional.empty(), api.servers().current());
    }

    @Test
    void serverFindUsesSharedHeartbeatAndCapacitySemantics() {
        when(jedis.get("jadedsync:servers:backend:lobby"))
                .thenReturn(serverJson("MAINTENANCE", 10, 10, System.currentTimeMillis()));
        ServerSnapshot snapshot = api.servers().find("lobby").toCompletableFuture().join().orElseThrow();
        assertEquals("lobby", snapshot.name());
        assertEquals(ServerStatus.FULL, snapshot.status());
        assertEquals(10, snapshot.capacity());
        assertEquals(10, snapshot.onlinePlayers());
        verify(jedis).close();
    }

    @Test
    void serverFindReturnsEmptyForMalformedRecords() {
        when(jedis.get("jadedsync:servers:backend:broken")).thenReturn("{not-json");

        assertEquals(Optional.empty(), api.servers().find("broken").toCompletableFuture().join());
        verify(jedis).close();
    }

    @Test
    void serverFindReturnsEmptyWhenRequiredFieldsAreMissing() {
        String json = new Document("address", "127.0.0.1").append("port", 25565)
                .append("heartbeat", System.currentTimeMillis()).toJson();
        when(jedis.get("jadedsync:servers:backend:incomplete")).thenReturn(json);

        assertEquals(Optional.empty(), api.servers().find("incomplete").toCompletableFuture().join());
    }

    @Test
    void serverFindReturnsEmptyWhenPortIsInvalid() {
        String json = new Document("serverName", "broken").append("address", "127.0.0.1")
                .append("port", 70_000).append("heartbeat", System.currentTimeMillis()).toJson();
        when(jedis.get("jadedsync:servers:backend:broken")).thenReturn(json);

        assertEquals(Optional.empty(), api.servers().find("broken").toCompletableFuture().join());
    }

    @Test
    void serverFindMarksExpiredHeartbeatsUnresponsive() {
        when(jedis.get("jadedsync:servers:backend:stale"))
                .thenReturn(serverJson("ONLINE", 0, 100, System.currentTimeMillis() - 91_000L));
        ServerSnapshot snapshot = api.servers().find("stale").toCompletableFuture().join().orElseThrow();
        assertEquals(ServerStatus.UNRESPONSIVE, snapshot.status());
    }

    @Test
    void unavailableRedisFailsTheOperation() {
        when(redis.isClosed()).thenReturn(true);

        assertThrows(CompletionException.class,
                () -> api.players().find(UUID.randomUUID()).toCompletableFuture().join());
        verify(pool, never()).getResource();
    }

    @Test
    void redisFailuresCompleteTheStageExceptionally() {
        when(pool.getResource()).thenThrow(new IllegalStateException("Redis unavailable"));

        assertThrows(CompletionException.class,
                () -> api.players().find(UUID.randomUUID()).toCompletableFuture().join());
    }

    @Test
    void closeDrainsOperationsAcceptedBeforeShutdown() throws Exception {
        java.util.concurrent.CountDownLatch workersEntered = new java.util.concurrent.CountDownLatch(2);
        java.util.concurrent.CountDownLatch releaseWorkers = new java.util.concurrent.CountDownLatch(1);
        when(jedis.get(anyString())).thenAnswer(invocation -> {
            workersEntered.countDown();
            assertTrue(releaseWorkers.await(5, java.util.concurrent.TimeUnit.SECONDS));
            return null;
        });

        var first = api.players().find(UUID.randomUUID()).toCompletableFuture();
        var second = api.players().find(UUID.randomUUID()).toCompletableFuture();
        assertTrue(workersEntered.await(5, java.util.concurrent.TimeUnit.SECONDS));

        var queued = api.players().find(UUID.randomUUID()).toCompletableFuture();
        Thread closer = new Thread(api::close, "JadedSync-API-Test-Close");
        closer.start();
        releaseWorkers.countDown();

        closer.join(5_000L);
        assertFalse(closer.isAlive(), "API close should finish after accepted work drains");
        assertEquals(Optional.empty(), first.join());
        assertEquals(Optional.empty(), second.join());
        assertEquals(Optional.empty(), queued.join());
    }

    @Test
    void closeFailsQueuedOperationsAbandonedAfterShutdownTimeout() throws Exception {
        java.util.concurrent.CountDownLatch workersEntered = new java.util.concurrent.CountDownLatch(2);
        java.util.concurrent.CountDownLatch releaseWorkers = new java.util.concurrent.CountDownLatch(1);
        when(jedis.get(anyString())).thenAnswer(invocation -> {
            workersEntered.countDown();
            releaseWorkers.await();
            return null;
        });

        var first = api.players().find(UUID.randomUUID()).toCompletableFuture();
        var second = api.players().find(UUID.randomUUID()).toCompletableFuture();
        assertTrue(workersEntered.await(5, java.util.concurrent.TimeUnit.SECONDS));
        var queued = api.players().find(UUID.randomUUID()).toCompletableFuture();

        Thread closer = new Thread(api::close, "JadedSync-API-Test-Forced-Close");
        closer.start();
        try {
            java.util.concurrent.ExecutionException failure = assertThrows(
                    java.util.concurrent.ExecutionException.class,
                    () -> queued.get(7, java.util.concurrent.TimeUnit.SECONDS));
            assertInstanceOf(java.util.concurrent.RejectedExecutionException.class, failure.getCause());
            closer.join(5_000L);
            assertFalse(closer.isAlive(), "API close should finish after forcing shutdown");
            assertTrue(first.isCompletedExceptionally());
            assertTrue(second.isCompletedExceptionally());
        }
        finally {
            releaseWorkers.countDown();
            closer.join(5_000L);
        }
    }

    @Test
    void apiRejectsOperationsAfterShutdown() {
        api.close();

        assertThrows(CompletionException.class,
                () -> api.players().find(UUID.randomUUID()).toCompletableFuture().join());
    }

    @Test
    void messagingDeduplicatesRecipientsBeforePublishing() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        api.messaging().sendMessage(List.of(first, second, first), "hello")
                .toCompletableFuture().join();

        verify(redis).publishRequired(eq("jadedsync"), argThat(payload -> {
            RedisMessage.Envelope envelope = RedisMessage.decode(payload);
            return envelope.type().equals("player.message")
                    && RedisMessage.readTargetUuids(envelope.payload()).equals(List.of(first, second))
                    && envelope.payload().getString("message").equals("hello");
        }));
    }

    @Test
    void publishFailuresCompleteTheStageExceptionally() {
        doThrow(new IllegalStateException("publish failed"))
                .when(redis).publishRequired(eq("jadedsync"), anyString());

        assertThrows(CompletionException.class,
                () -> api.messaging().sendMessage(List.of(UUID.randomUUID()), "hello")
                        .toCompletableFuture().join());
    }

    @Test
    void connectDeduplicatesRecipientsAndTrimsDestination() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        api.messaging().connect(List.of(first, second, first), "  survival  ")
                .toCompletableFuture().join();

        verify(redis).publishRequired(eq("jadedsync"), argThat(payload -> {
            RedisMessage.Envelope envelope = RedisMessage.decode(payload);
            return envelope.type().equals("player.connect")
                    && RedisMessage.readTargetUuids(envelope.payload()).equals(List.of(first, second))
                    && envelope.payload().getString("server").equals("survival");
        }));
    }

    @Test
    void invalidMessagingArgumentsAreRejectedConsistently() {
        assertThrows(NullPointerException.class,
                () -> api.messaging().sendMessage(List.of(UUID.randomUUID()), null));
        assertThrows(CompletionException.class,
                () -> api.messaging().connect(List.of(UUID.randomUUID()), "  ").toCompletableFuture().join());
        assertThrows(CompletionException.class,
                () -> api.messaging().connect(List.of(UUID.randomUUID()), null).toCompletableFuture().join());
        verify(redis, never()).publishRequired(anyString(), anyString());
    }

    @Test
    void emptyMessagingDoesNotPublish() {
        assertDoesNotThrow(() -> api.messaging().sendMessage(List.of(), "hello").toCompletableFuture().join());
        assertDoesNotThrow(() -> api.messaging().connect(List.of(), "survival").toCompletableFuture().join());
        verify(redis, never()).publishRequired(anyString(), anyString());
    }


    private static String serverJson(String status, int online, int capacity, long heartbeat) {
        return new Document("serverName", "lobby").append("address", "127.0.0.1")
                .append("port", 25565).append("status", status).append("online", online)
                .append("capacity", capacity).append("heartbeat", heartbeat)
                .append("startTime", heartbeat - 60_000L).append("version", "test").toJson();
    }

    private static String playerJson(UUID uuid, String name) {
        return new Document("uuid", uuid.toString()).append("name", name).toJson();
    }
}
