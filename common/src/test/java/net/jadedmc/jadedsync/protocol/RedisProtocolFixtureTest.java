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
        final String fixtureJson;
        try (InputStream input = getClass().getResourceAsStream("/protocol/redis-v1-fixtures.json")) {
            assertNotNull(input, "Protocol fixtures must be present on the test classpath");
            fixtureJson = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }

        final Document fixtureDocument = Document.parse(fixtureJson);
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

            final String reencoded = RedisMessage.encode(decoded.type(), decoded.payload());
            final RedisMessage.Envelope roundTripped = RedisMessage.decode(reencoded);
            assertEquals(decoded.type(), roundTripped.type());
            assertEquals(decoded.payload(), roundTripped.payload());
            assertTrue(reencoded.getBytes(StandardCharsets.UTF_8).length <= RedisMessage.MAX_MESSAGE_BYTES);
        }
    }
}
