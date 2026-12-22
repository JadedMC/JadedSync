package net.jadedmc.jadedsync.protocol;

import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RedisProtocolFixtureTest {
    @Test
    void everyPublishedV1FixtureDecodesAndRoundTrips() throws IOException {
        final Document fixtureDocument = readJsonResource("/protocol/redis-v1-fixtures.json");
        @SuppressWarnings("unchecked")
        final List<Document> messages = (List<Document>) fixtureDocument.get("messages");
        assertNotNull(messages);
        assertEquals(List.of("player.message", "player.connect", "instance.status",
                        "integration.message", "server.register", "server.unregister", "player.session"),
                messages.stream().map(message -> message.getString("type")).toList());

        for (Document fixture : messages) {
            final String encodedFixture = fixture.toJson();
            final RedisMessage.Envelope decoded = RedisMessage.decode(encodedFixture);
            assertEquals(fixture.getString("type"), decoded.type());
            assertEquals(fixture.get("payload"), decoded.payload());
            assertPayloadConforms(decoded.type(), decoded.payload());

            final String reencoded = RedisMessage.encode(decoded.type(), decoded.payload());
            final RedisMessage.Envelope roundTripped = RedisMessage.decode(reencoded);
            assertEquals(decoded.type(), roundTripped.type());
            assertEquals(decoded.payload(), roundTripped.payload());
            assertTrue(reencoded.getBytes(StandardCharsets.UTF_8).length <= RedisMessage.MAX_MESSAGE_BYTES);
        }
    }

    @Test
    void publishedSchemaDeclaresCanonicalUuidShapeAndEveryMessageType() throws IOException {
        final Document schema = readJsonResource("/protocol/redis-message-v1.schema.json");
        assertEquals("object", schema.getString("type"));
        assertEquals(List.of("version", "type", "payload"), schema.getList("required", String.class));

        final Document definitions = (Document) schema.get("$defs");
        final Document canonicalUuid = (Document) definitions.get("canonicalUuid");
        assertEquals("string", canonicalUuid.getString("type"));
        assertTrue(canonicalUuid.getString("pattern").contains("{8}-"));
        assertTrue(canonicalUuid.getString("pattern").contains("{12}"));

        final Document typeProperty = (Document) ((Document) schema.get("properties")).get("type");
        assertEquals(List.of("player.message", "player.connect", "instance.status",
                        "integration.message", "server.register", "server.unregister", "player.session"),
                typeProperty.getList("enum", String.class));
    }

    private static Document readJsonResource(final String resource) throws IOException {
        try (InputStream input = RedisProtocolFixtureTest.class.getResourceAsStream(resource)) {
            assertNotNull(input, "Required protocol resource must be present: " + resource);
            return Document.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static void assertPayloadConforms(final String type, final Document payload) {
        switch (type) {
            case "player.message" -> {
                assertEquals(1, RedisMessage.readTargetUuids(payload).size());
                assertTrue(payload.get("message") instanceof String);
            }
            case "player.connect" -> {
                assertEquals(1, RedisMessage.readTargetUuids(payload).size());
                assertNonBlankString(payload, "server");
            }
            case "instance.status" -> {
                assertNonBlankString(payload, "name");
                assertTrue(List.of("ONLINE", "FULL", "UNRESPONSIVE", "CLOSED", "MAINTENANCE")
                        .contains(payload.getString("status")));
            }
            case "integration.message" -> {
                assertNonBlankString(payload, "integration");
                assertTrue(payload.get("message") instanceof String);
            }
            case "server.register", "server.unregister" -> {
                assertNonBlankString(payload, "name");
                assertNonBlankString(payload, "address");
                assertTrue(payload.get("port") instanceof Integer port && port >= 1 && port <= 65535);
            }
            case "player.session" -> {
                final RedisMessage.PlayerSession session = RedisMessage.readPlayerSession(payload);
                assertNotNull(session.playerId());
            }
            default -> fail("Fixture contains an unsupported message type: " + type);
        }
    }

    private static void assertNonBlankString(final Document payload, final String field) {
        assertTrue(payload.get(field) instanceof String value && !value.isBlank(),
                () -> "Expected non-blank string field: " + field);
    }
}
