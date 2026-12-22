/*
 * This file is part of JadedSync, licensed under the MIT License.
 *
 * Copyright (c) JadedMC
 * Copyright (c) contributors
 */
package net.jadedmc.jadedsync.protocol;

import org.bson.Document;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Versioned JSON envelope and validation rules for JadedSync Redis messages.
 *
 * This class deliberately has no dependency on Bukkit or Velocity APIs.
 */
public final class RedisMessage {
    public static final int CURRENT_VERSION = 1;
    public static final int MAX_MESSAGE_BYTES = 1_048_576;
    public static final int MAX_TARGET_UUIDS = 1_000;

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

    /**
     * Validates the complete UUID target list before any platform work is performed.
     */
    public static List<UUID> readTargetUuids(final Document payload) {
        Objects.requireNonNull(payload, "payload");
        final Object rawUuids = payload.get("uuids");
        if (!(rawUuids instanceof List<?> values) || values.isEmpty()
                || values.size() > MAX_TARGET_UUIDS) {
            throw new IllegalArgumentException("Message requires between 1 and "
                    + MAX_TARGET_UUIDS + " target UUIDs");
        }

        final List<UUID> uuids = new ArrayList<>(values.size());
        for (Object value : values) {
            if (!(value instanceof String uuid)) {
                throw new IllegalArgumentException("Target UUIDs must be strings");
            }
            uuids.add(parseCanonicalUuid(uuid, "Target UUID"));
        }
        return List.copyOf(uuids);
    }

    /**
     * Reads and validates a proxy-issued backend session notification.
     *
     * The token is opaque: platform adapters must preserve it exactly and must
     * never replace a captured token with a later value during persistence.
     */
    public static PlayerSession readPlayerSession(final Document payload) {
        Objects.requireNonNull(payload, "payload");
        final Object rawUuid = payload.get("uuid");
        final Object rawToken = payload.get("token");
        final Object rawBackend = payload.get("backend");
        if (!(rawUuid instanceof String uuid)) {
            throw new IllegalArgumentException("Session UUID must be a string");
        }
        if (!(rawToken instanceof String token)) {
            throw new IllegalArgumentException("Session token must be a string");
        }
        if (!(rawBackend instanceof String backend)) {
            throw new IllegalArgumentException("Session backend must be a string");
        }

        final UUID playerId = parseCanonicalUuid(uuid, "Session UUID");
        if (token.isBlank() || token.length() > 128
                || token.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Session token must be non-blank, whitespace-free, and at most 128 characters");
        }
        if (backend.isBlank() || backend.length() > 128) {
            throw new IllegalArgumentException("Session backend must be non-blank and at most 128 characters");
        }
        return new PlayerSession(playerId, token, backend);
    }

    public record PlayerSession(UUID playerId, String token, String backend) {
        public PlayerSession {
            Objects.requireNonNull(playerId, "Player UUID must not be null");
            if (token == null || token.isBlank() || token.length() > 128
                    || token.chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalArgumentException("Invalid session token");
            }
            if (backend == null || backend.isBlank() || backend.length() > 128) {
                throw new IllegalArgumentException("Invalid session backend");
            }
        }
    }

    private static UUID parseCanonicalUuid(final String rawUuid, final String fieldName) {
        try {
            final UUID parsed = UUID.fromString(Objects.requireNonNull(rawUuid, fieldName + " is missing"));
            if (!parsed.toString().equalsIgnoreCase(rawUuid)) {
                throw new IllegalArgumentException(fieldName + " must use the canonical hyphenated UUID format");
            }
            return parsed;
        }
        catch (RuntimeException exception) {
            throw new IllegalArgumentException(fieldName + " must be a valid canonical UUID", exception);
        }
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