package net.jadedmc.jadedsync.protocol;

import org.bson.Document;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RedisMessageTest {
    @Test
    void roundTripsStructuredPayloadIncludingWhitespaceAndUnicode() {
        Document payload = new Document("message", "Hello from Paper — welcome!")
                .append("uuids", java.util.List.of("00000000-0000-0000-0000-000000000000"));

        RedisMessage.Envelope decoded = RedisMessage.decode(RedisMessage.encode("player.message", payload));

        assertEquals("player.message", decoded.type());
        assertEquals(payload, decoded.payload());
    }

    @Test
    void rejectsBlankOrMissingMessageParts() {
        assertThrows(IllegalArgumentException.class, () -> RedisMessage.encode(" ", new Document()));
        assertThrows(NullPointerException.class, () -> RedisMessage.encode("test", null));
        assertThrows(IllegalArgumentException.class, () -> RedisMessage.decode(" "));
        assertThrows(IllegalArgumentException.class, () -> RedisMessage.decode("{}"));
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.decode("{\\"version\\":1,\\"type\\":\\"test\\",\\"payload\\":[]}"));
    }

    @Test
    void rejectsUnsupportedAndNonIntegralVersions() {
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.decode("{\\"version\\":2,\\"type\\":\\"test\\",\\"payload\\":{}}"));
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.decode("{\\"version\\":1.5,\\"type\\":\\"test\\",\\"payload\\":{}}"));
    }

    @Test
    void rejectsMalformedJsonAndOversizedMessages() {
        assertThrows(IllegalArgumentException.class, () -> RedisMessage.decode("{not-json"));
        String oversized = "x".repeat(RedisMessage.MAX_MESSAGE_BYTES + 1);
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.decode("{\\"version\\":1,\\"type\\":\\"test\\",\\"payload\\":{\\"data\\":\\"" + oversized + "\\"}}"));
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.encode("test", new Document("data", oversized)));
    }

    @Test
    void envelopeDoesNotExposeItsMutablePayload() {
        RedisMessage.Envelope envelope = RedisMessage.decode(
                "{\\"version\\":1,\\"type\\":\\"test\\",\\"payload\\":{\\"value\\":\\"before\\"}}");

        envelope.payload().put("value", "after");

        assertEquals("before", envelope.payload().getString("value"));
    }

    @Test
    void readsValidatedPlayerSessionNotifications() {
        final var session = RedisMessage.readPlayerSession(new Document("uuid",
                "00000000-0000-0000-0000-000000000000")
                .append("token", "opaque-session-token")
                .append("backend", "survival-1"));

        assertEquals(java.util.UUID.fromString("00000000-0000-0000-0000-000000000000"), session.playerId());
        assertEquals("opaque-session-token", session.token());
        assertEquals("survival-1", session.backend());
    }

    @Test
    void rejectsInvalidPlayerSessionNotifications() {
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.readPlayerSession(new Document("uuid", "bad")
                        .append("token", "token").append("backend", "survival")));
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.readPlayerSession(new Document("uuid", "1-1-1-1-1")
                        .append("token", "token").append("backend", "survival")));
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.readPlayerSession(new Document("uuid",
                        "00000000-0000-0000-0000-000000000000")
                        .append("token", " ").append("backend", "survival")));
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.readPlayerSession(new Document("uuid",
                        "00000000-0000-0000-0000-000000000000")
                        .append("token", "x".repeat(129)).append("backend", "survival")));
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.readPlayerSession(new Document("uuid",
                        "00000000-0000-0000-0000-000000000000")
                        .append("token", "token").append("backend", "")));
    }

    @Test
    void rejectsNonStringPlayerSessionFieldsAsProtocolErrors() {
        final String uuid = "00000000-0000-0000-0000-000000000000";
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.readPlayerSession(new Document("uuid", 42)
                        .append("token", "token").append("backend", "survival")));
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.readPlayerSession(new Document("uuid", uuid)
                        .append("token", 42).append("backend", "survival")));
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.readPlayerSession(new Document("uuid", uuid)
                        .append("token", "token").append("backend", 42)));
    }

    @Test
    void validatesAndBoundsTargetUuidLists() {
        Document valid = new Document("uuids",
                java.util.List.of("00000000-0000-0000-0000-000000000000"));
        assertEquals(1, RedisMessage.readTargetUuids(valid).size());
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.readTargetUuids(new Document("uuids", java.util.List.of("not-a-uuid"))));
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.readTargetUuids(new Document("uuids", java.util.List.of("1-1-1-1-1"))));
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.readTargetUuids(new Document("uuids", java.util.List.of(42))));
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.readTargetUuids(new Document("uuids", java.util.List.of())));
        assertThrows(IllegalArgumentException.class,
                () -> RedisMessage.readTargetUuids(new Document("uuids",
                        java.util.Collections.nCopies(RedisMessage.MAX_TARGET_UUIDS + 1,
                                "00000000-0000-0000-0000-000000000000"))));
    }
}