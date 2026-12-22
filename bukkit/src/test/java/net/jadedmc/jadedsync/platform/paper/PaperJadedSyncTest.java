/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.platform.paper;

import net.jadedmc.jadedsync.JadedSyncBukkitPlugin;
import net.jadedmc.jadedsync.api.PlayerSnapshot;
import net.jadedmc.jadedsync.database.Redis;
import net.jadedmc.jadedsync.protocol.RedisMessage;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class PaperJadedSyncTest {
    private JadedSyncBukkitPlugin plugin;
    private Redis redis;
    private ExecutorService executor;
    private PaperJadedSync api;

    @BeforeEach
    void setUp() {
        plugin = mock(JadedSyncBukkitPlugin.class);
        redis = mock(Redis.class);
        executor = Executors.newSingleThreadExecutor();
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getAsyncExecutor()).thenReturn(executor);
        when(plugin.getRedis()).thenReturn(redis);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("JadedSyncTest"));
        when(redis.isSet()).thenReturn(true);
        when(redis.isClosed()).thenReturn(false);
        api = new PaperJadedSync(plugin);
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
    }

    @Test
    void findReturnsEmptyWhenRedisKeyIsMissing() {
        UUID playerId = UUID.randomUUID();
        when(redis.get("jadedsync:players:" + playerId)).thenReturn(null);

        assertEquals(Optional.empty(), api.players().find(playerId).toCompletableFuture().join());
    }

    @Test
    void findPropagatesMalformedPlayerRecords() {
        UUID playerId = UUID.randomUUID();
        when(redis.get("jadedsync:players:" + playerId)).thenReturn("{not-json");

        assertThrows(CompletionException.class,
                () -> api.players().find(playerId).toCompletableFuture().join());
    }

    @Test
    void findAllSkipsMalformedAndMissingRecordsAndPreservesInputOrder() {
        UUID first = UUID.randomUUID();
        UUID malformed = UUID.randomUUID();
        UUID missing = UUID.randomUUID();
        UUID last = UUID.randomUUID();
        when(redis.getMany(anyCollection())).thenReturn(Map.of(
                "jadedsync:players:" + first, playerJson(first, "First"),
                "jadedsync:players:" + malformed, "{broken",
                "jadedsync:players:" + last, playerJson(last, "Last")));

        List<PlayerSnapshot> result = api.players().findAll(List.of(first, malformed, missing, last, first))
                .toCompletableFuture().join();

        assertEquals(List.of(first, last), result.stream().map(PlayerSnapshot::uniqueId).toList());
    }

    @Test
    void redisFailuresCompleteTheStageExceptionally() {
        UUID playerId = UUID.randomUUID();
        when(redis.get(anyString())).thenThrow(new IllegalStateException("Redis unavailable"));

        assertThrows(CompletionException.class,
                () -> api.players().find(playerId).toCompletableFuture().join());
    }

    @Test
    void closedRedisFailsTheOperation() {
        when(redis.isClosed()).thenReturn(true);

        assertThrows(CompletionException.class,
                () -> api.players().find(UUID.randomUUID()).toCompletableFuture().join());
    }

    @Test
    void disabledPluginFailsAcceptedWork() {
        when(plugin.isEnabled()).thenReturn(false);

        assertThrows(CompletionException.class,
                () -> api.players().find(UUID.randomUUID()).toCompletableFuture().join());
    }

    @Test
    void executorRejectionIsReportedThroughTheStage() {
        executor.shutdownNow();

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
    void emptyMessagingDoesNotRequireRedisOrPublish() {
        when(redis.isSet()).thenReturn(false);

        assertDoesNotThrow(() -> api.messaging().sendMessage(List.of(), "hello").toCompletableFuture().join());
        verify(redis, never()).publishRequired(anyString(), anyString());
    }

    private static String playerJson(UUID uuid, String name) {
        return new Document("uuid", uuid.toString()).append("name", name).toJson();
    }
}
