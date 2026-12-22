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

import static org.junit.jupiter.api.Assertions.*;

class SnapshotContractTest {
    @Test
    void playerSnapshotCopiesIntegrationDataAndNormalizesOptionalStrings() {
        Map<String, String> source = new HashMap<>();
        source.put("permissions", "{\"rank\":\"vip\"}");

        PlayerSnapshot snapshot = new PlayerSnapshot(
                UUID.randomUUID(), "ExamplePlayer", null, Instant.ofEpochMilli(123L), null, source);
        source.put("other", "{}");

        assertEquals("", snapshot.skin());
        assertEquals("", snapshot.server());
        assertEquals(Map.of("permissions", "{\"rank\":\"vip\"}"), snapshot.integrationData());
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.integrationData().put("other", "{}"));
    }

    @Test
    void playerSnapshotRejectsMissingOrBlankIdentity() {
        assertThrows(NullPointerException.class,
                () -> new PlayerSnapshot(null, "Player", "", Instant.EPOCH, "", Map.of()));
        assertThrows(NullPointerException.class,
                () -> new PlayerSnapshot(UUID.randomUUID(), null, "", Instant.EPOCH, "", Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new PlayerSnapshot(UUID.randomUUID(), "  ", "", Instant.EPOCH, "", Map.of()));
    }

    @Test
    void serverSnapshotCopiesCollectionsNormalizesStatusAndClampsOpenSlots() {
        List<UUID> players = new ArrayList<>(List.of(UUID.randomUUID()));
        List<String> tags = new ArrayList<>(List.of("survival"));
        Map<String, String> integrations = new HashMap<>(Map.of("example", "{}"));

        ServerSnapshot snapshot = new ServerSnapshot("survival-1", "127.0.0.1",
                25565, ServerStatus.ONLINE, 20, 25, Instant.ofEpochMilli(100L), Instant.ofEpochMilli(200L), null, players, tags, integrations);

        players.clear();
        tags.add("modified");
        integrations.put("modified", "{}");

        assertEquals(ServerStatus.ONLINE, snapshot.status());
        assertEquals("", snapshot.version());
        assertEquals(0, snapshot.openSlots());
        assertEquals(1, snapshot.players().size());
        assertEquals(List.of("survival"), snapshot.tags());
        assertEquals(Map.of("example", "{}"), snapshot.integrationData());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.players().clear());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.tags().add("other"));
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.integrationData().put("other", "{}"));
    }

    @Test
    void serverSnapshotNormalizesUnknownStatusAndCalculatesAvailableSlots() {
        ServerSnapshot snapshot = new ServerSnapshot("lobby", "localhost",
                25566, ServerStatus.from("future-state"), 30, 12, Instant.EPOCH, Instant.EPOCH, "1.21",
                List.of(), List.of(), Map.of());

        assertEquals(ServerStatus.UNKNOWN, snapshot.status());
        assertEquals(18, snapshot.openSlots());
    }

    @Test
    void serverStatusMapsKnownValuesCaseInsensitivelyAndUnknownValuesSafely() {
        for (ServerStatus status : List.of(ServerStatus.ONLINE, ServerStatus.FULL,
                ServerStatus.UNRESPONSIVE, ServerStatus.CLOSED, ServerStatus.MAINTENANCE)) {
            assertEquals(status, ServerStatus.from(status.name().toLowerCase(java.util.Locale.ROOT)));
        }
        assertEquals(ServerStatus.UNKNOWN, ServerStatus.from(null));
        assertEquals(ServerStatus.UNKNOWN, ServerStatus.from("future-state"));
    }

    @Test
    void snapshotsRequireExplicitInstants() {
        assertThrows(NullPointerException.class, () -> new PlayerSnapshot(
                UUID.randomUUID(), "Player", "", null, "", Map.of()));
        assertThrows(NullPointerException.class, () -> new ServerSnapshot(
                "lobby", "localhost", 25565, ServerStatus.ONLINE, 10, 0,
                null, Instant.EPOCH, "", List.of(), List.of(), Map.of()));
    }

    @Test
    void serverSnapshotRejectsInvalidIdentityAndCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new ServerSnapshot(
                " ", "localhost", 25565, ServerStatus.ONLINE, 10, 0, Instant.EPOCH, Instant.EPOCH, "",
                List.of(), List.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new ServerSnapshot(
                "lobby", "localhost", 0, ServerStatus.ONLINE, 10, 0, Instant.EPOCH, Instant.EPOCH, "",
                List.of(), List.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new ServerSnapshot(
                "lobby", "localhost", 25565, ServerStatus.ONLINE, -1, 0, Instant.EPOCH, Instant.EPOCH, "",
                List.of(), List.of(), Map.of()));
    }
}
