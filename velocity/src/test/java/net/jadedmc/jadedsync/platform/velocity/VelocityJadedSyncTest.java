/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.platform.velocity;

import net.jadedmc.jadedsync.JadedSyncVelocityPlugin;
import net.jadedmc.jadedsync.api.PlayerSnapshot;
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
    void emptyMessagingDoesNotPublish() {
        assertDoesNotThrow(() -> api.messaging().sendMessage(List.of(), "hello").toCompletableFuture().join());
        verify(redis, never()).publishRequired(anyString(), anyString());
    }

    private static String playerJson(UUID uuid, String name) {
        return new Document("uuid", uuid.toString()).append("name", name).toJson();
    }
}
