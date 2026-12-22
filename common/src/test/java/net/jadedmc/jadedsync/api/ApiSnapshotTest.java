/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.time.Instant;
import net.jadedmc.jadedsync.api.ServerStatus;

import static org.junit.jupiter.api.Assertions.*;

class ApiSnapshotTest {
    @Test
    void playerSnapshotCopiesIntegrationData() {
        Map<String, String> integrations = new HashMap<>();
        integrations.put("permissions", "{\"rank\":\"admin\"}");

        PlayerSnapshot snapshot = new PlayerSnapshot(
                UUID.randomUUID(), "Example", "", Instant.ofEpochMilli(123L), "lobby", integrations);
        integrations.put("permissions", "{}");

        assertEquals("{\"rank\":\"admin\"}", snapshot.integrationData().get("permissions"));
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.integrationData().put("other", "{}"));
    }

    @Test
    void serverSnapshotCopiesCollectionsAndClampsOpenSlots() {
        List<UUID> players = new ArrayList<>(List.of(UUID.randomUUID()));
        List<String> tags = new ArrayList<>(List.of("survival"));
        ServerSnapshot snapshot = new ServerSnapshot(
                "survival-1", "127.0.0.1", 25565, ServerStatus.ONLINE, 10, 12,
                Instant.ofEpochMilli(100L), Instant.ofEpochMilli(200L), "1.21", players, tags, Map.of());
        players.clear();
        tags.add("changed");

        assertEquals(1, snapshot.players().size());
        assertEquals(List.of("survival"), snapshot.tags());
        assertEquals(0, snapshot.openSlots());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.tags().add("other"));
    }

    @Test
    void serverSnapshotNormalizesKnownAndUnknownStatuses() {
        assertEquals(ServerStatus.UNKNOWN, new ServerSnapshot(
                "server", "localhost", 25565, null, 10, 0,
                Instant.EPOCH, Instant.EPOCH, "", List.of(), List.of(), Map.of()).status());
        assertEquals(ServerStatus.UNKNOWN, new ServerSnapshot(
                "server", "localhost", 25565, ServerStatus.from("future-state"), 10, 0,
                Instant.EPOCH, Instant.EPOCH, "", List.of(), List.of(), Map.of()).status());
        assertEquals(ServerStatus.ONLINE, new ServerSnapshot(
                "server", "localhost", 25565, ServerStatus.from("online"), 10, 0,
                Instant.EPOCH, Instant.EPOCH, "", List.of(), List.of(), Map.of()).status());
        assertEquals(ServerStatus.MAINTENANCE, new ServerSnapshot(
                "server", "localhost", 25565, ServerStatus.MAINTENANCE, 10, 0,
                Instant.EPOCH, Instant.EPOCH, "", List.of(), List.of(), Map.of()).status());
    }

    @Test
    void serverSnapshotRejectsBlankIdentityAndAddress() {
        assertThrows(IllegalArgumentException.class, () -> new ServerSnapshot(
                "", "localhost", 25565, ServerStatus.ONLINE, 10, 0,
                Instant.EPOCH, Instant.EPOCH, "", List.of(), List.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new ServerSnapshot(
                "server", "   ", 25565, ServerStatus.ONLINE, 10, 0,
                Instant.EPOCH, Instant.EPOCH, "", List.of(), List.of(), Map.of()));
    }

    @Test
    void serverSnapshotRejectsInvalidPort() {
        assertThrows(IllegalArgumentException.class, () -> new ServerSnapshot(
                "bad", "localhost", 0, ServerStatus.ONLINE, 10, 0,
                Instant.EPOCH, Instant.EPOCH, "", List.of(), List.of(), Map.of()));
    }
    @Test
    void playerSnapshotNormalizesNullableDisplayFields() {
        PlayerSnapshot snapshot = new PlayerSnapshot(
                UUID.randomUUID(), "Example", null, Instant.EPOCH, null, Map.of());

        assertEquals("", snapshot.skin());
        assertEquals("", snapshot.server());
    }

    @Test
    void playerSnapshotRejectsBlankName() {
        assertThrows(IllegalArgumentException.class, () -> new PlayerSnapshot(
                UUID.randomUUID(), "  ", "", Instant.EPOCH, "", Map.of()));
    }

    @Test
    void playerSnapshotRejectsNullIdentityAndMutableData() {
        assertThrows(NullPointerException.class, () -> new PlayerSnapshot(
                null, "Example", "", Instant.EPOCH, "", Map.of()));
        assertThrows(NullPointerException.class, () -> new PlayerSnapshot(
                UUID.randomUUID(), "Example", "", Instant.EPOCH, "", null));
    }

    @Test
    void serverSnapshotRejectsNegativeCapacityAndOnlineCount() {
        assertThrows(IllegalArgumentException.class, () -> new ServerSnapshot(
                "survival-1", "127.0.0.1", 25565, ServerStatus.ONLINE, -1, 0,
                Instant.EPOCH, Instant.EPOCH, "", List.of(), List.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new ServerSnapshot(
                "survival-1", "127.0.0.1", 25565, ServerStatus.ONLINE, 10, -1,
                Instant.EPOCH, Instant.EPOCH, "", List.of(), List.of(), Map.of()));
    }

    @Test
    void serverSnapshotRejectsNullCollections() {
        assertThrows(NullPointerException.class, () -> new ServerSnapshot(
                "survival-1", "127.0.0.1", 25565, ServerStatus.ONLINE, 10, 0,
                Instant.EPOCH, Instant.EPOCH, "", null, List.of(), Map.of()));
        assertThrows(NullPointerException.class, () -> new ServerSnapshot(
                "survival-1", "127.0.0.1", 25565, ServerStatus.ONLINE, 10, 0,
                Instant.EPOCH, Instant.EPOCH, "", List.of(), List.of(), null));
    }

}
