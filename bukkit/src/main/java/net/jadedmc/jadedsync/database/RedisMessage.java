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
        final String json = new Document("version", CURRENT_VERSION)
                .append("type", type)
                .append("payload", new Document(Objects.requireNonNull(payload, "payload")))
                .toJson();
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_MESSAGE_BYTES) {
            throw new IllegalArgumentException("Message exceeds the 1 MiB size limit");
        }
        return json;
    }

    public static Envelope decode(final String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("Message must not be blank");
        }
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_MESSAGE_BYTES) {
            throw new IllegalArgumentException("Message exceeds the 1 MiB size limit");
        }

        final Document document = Document.parse(json);
        final Integer version = document.getInteger("version");
        if (version == null || version != CURRENT_VERSION) {
            throw new IllegalArgumentException("Unsupported or missing message version");
        }

        final String type = document.getString("type");
        final Document payload = document.get("payload", Document.class);
        if (type == null || type.isBlank() || payload == null) {
            throw new IllegalArgumentException("Message requires a type and payload object");
        }
        return new Envelope(type, payload);
    }

    public record Envelope(String type, Document payload) {
    }
}
