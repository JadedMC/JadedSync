package net.jadedmc.jadedsync.protocol;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPubSub;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class SessionScriptsIntegrationTest {
    private static final String CHANNEL = "jadedsync";
    private static final String PLAYER_ID = UUID.randomUUID().toString();
    private static final String SESSION_KEY = "jadedsync:sessions:" + PLAYER_ID;
    private static final String BACKEND_KEY = "jadedsync:session-backends:" + PLAYER_ID;
    private static final String PLAYER_KEY = "jadedsync:players:" + PLAYER_ID;

    @Container
    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
                    .withExposedPorts(6379);

    @BeforeEach
    void clearPlayerKeys() {
        try (Jedis jedis = client()) {
            jedis.del(SESSION_KEY, BACKEND_KEY, PLAYER_KEY);
        }
    }

    @Test
    void installAtomicallyStoresSessionAndPublishesNotification() throws Exception {
        final String token = UUID.randomUUID().toString();
        final String backend = "lobby-1";
        final String notification = "{\"type\":\"player.session\",\"token\":\"" + token + "\"}";
        final CountDownLatch subscribed = new CountDownLatch(1);
        final CountDownLatch received = new CountDownLatch(1);
        final AtomicReference<String> published = new AtomicReference<>();

        final Thread subscriber = new Thread(() -> {
            try (Jedis jedis = client()) {
                jedis.subscribe(new JedisPubSub() {
                    @Override
                    public void onSubscribe(String channel, int count) {
                        subscribed.countDown();
                    }

                    @Override
                    public void onMessage(String channel, String message) {
                        published.set(message);
                        received.countDown();
                        unsubscribe();
                    }
                }, CHANNEL);
            }
        }, "session-script-test-subscriber");
        subscriber.setDaemon(true);
        subscriber.start();

        assertTrue(subscribed.await(5, TimeUnit.SECONDS), "Redis subscriber did not subscribe");
        try (Jedis jedis = client()) {
            Object result = jedis.eval(SessionScripts.INSTALL,
                    List.of(SESSION_KEY, BACKEND_KEY, CHANNEL),
                    List.of(token, backend, notification));
            assertEquals(1L, result);
        }

        assertTrue(received.await(5, TimeUnit.SECONDS), "Session notification was not published");
        try (Jedis jedis = client()) {
            assertEquals(token, jedis.get(SESSION_KEY));
            assertEquals(backend, jedis.get(BACKEND_KEY));
            assertEquals(notification, published.get());
        }
    }

    @Test
    void playerWriteAcceptsOnlyTheActiveSessionToken() {
        final String activeToken = UUID.randomUUID().toString();
        final String staleToken = UUID.randomUUID().toString();

        try (Jedis jedis = client()) {
            jedis.set(SESSION_KEY, activeToken);

            Object accepted = jedis.eval(SessionScripts.SET_PLAYER_IF_ACTIVE,
                    List.of(SESSION_KEY, PLAYER_KEY), List.of(activeToken, "{\"revision\":2}"));
            Object rejected = jedis.eval(SessionScripts.SET_PLAYER_IF_ACTIVE,
                    List.of(SESSION_KEY, PLAYER_KEY), List.of(staleToken, "{\"revision\":1}"));

            assertEquals(1L, accepted);
            assertEquals(0L, rejected);
            assertEquals("{\"revision\":2}", jedis.get(PLAYER_KEY));
        }
    }

    @Test
    void disconnectCleanupCannotDeleteANewerSession() {
        final String oldToken = UUID.randomUUID().toString();
        final String newToken = UUID.randomUUID().toString();

        try (Jedis jedis = client()) {
            jedis.set(SESSION_KEY, newToken);
            jedis.set(BACKEND_KEY, "survival-2");
            jedis.set(PLAYER_KEY, "{\"online\":true}");

            Object staleCleanup = jedis.eval(SessionScripts.DELETE_IF_ACTIVE,
                    List.of(SESSION_KEY, BACKEND_KEY, PLAYER_KEY), List.of(oldToken));

            assertEquals(0L, staleCleanup);
            assertEquals(newToken, jedis.get(SESSION_KEY));
            assertEquals("survival-2", jedis.get(BACKEND_KEY));
            assertEquals("{\"online\":true}", jedis.get(PLAYER_KEY));

            Object currentCleanup = jedis.eval(SessionScripts.DELETE_IF_ACTIVE,
                    List.of(SESSION_KEY, BACKEND_KEY, PLAYER_KEY), List.of(newToken));

            assertEquals(1L, currentCleanup);
            assertNull(jedis.get(SESSION_KEY));
            assertNull(jedis.get(BACKEND_KEY));
            assertNull(jedis.get(PLAYER_KEY));
        }
    }

    private static Jedis client() {
        return new Jedis(REDIS.getHost(), REDIS.getMappedPort(6379));
    }
}
