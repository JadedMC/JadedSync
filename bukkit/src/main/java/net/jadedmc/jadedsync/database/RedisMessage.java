/*
 * JadedSync Redis message envelope.
 * Copyright (c) JadedMC and contributors. Licensed under the MIT License.
 */
package net.jadedmc.jadedsync.database;

import org.bson.Document;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Versioned JSON envelope shared by the Bukkit and Velocity Redis adapters.
 */
public final class RedisMessage {
    public static final int CURRENT_VERSION = 1;
    public static final int MAX_MESSAGE_BYTES = 1_048_576;

    private RedisMessage() {
    }

    public static String encode(final String type, final Document payload) {
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("Message type must not be blank");
        }
        final Document safePayload = new Document(Objects.requireNonNull(payload, "payload"));
        final String json = new Document("version", CURRENT_VERSION)
                .append("type", type)
                .append("payload", safePayload)
                .toJson();
        ensureWithinSizeLimit(json);
        return json;
    }

    public static Envelope decode(final String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("Message must not be blank");
        }
        ensureWithinSizeLimit(json);

        final Document document;
        try {
            document = Document.parse(json);
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("Message must be a valid JSON object", exception);
        }

        final Object rawVersion = document.get("version");
        if (!(rawVersion instanceof Number version)
                || version.doubleValue() != CURRENT_VERSION) {
            throw new IllegalArgumentException("Unsupported or missing message version");
        }

        final Object rawType = document.get("type");
        final Object rawPayload = document.get("payload");
        if (!(rawType instanceof String type) || type.isBlank()
                || !(rawPayload instanceof Document payload)) {
            throw new IllegalArgumentException("Message requires a non-blank type and payload object");
        }
        return new Envelope(type, payload);
    }

    private static void ensureWithinSizeLimit(final String message) {
        if (message.getBytes(StandardCharsets.UTF_8).length > MAX_MESSAGE_BYTES) {
            throw new IllegalArgumentException("Message exceeds the 1 MiB size limit");
        }
    }

    public record Envelope(String type, Document payload) {
        public Envelope {
            if (type == null || type.isBlank()) {
                throw new IllegalArgumentException("Message type must not be blank");
            }
            payload = new Document(Objects.requireNonNull(payload, "payload"));
        }

        @Override
        public Document payload() {
            return new Document(payload);
        }
    }
}
