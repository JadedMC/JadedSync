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

import static org.junit.jupiter.api.Assertions.*;

class SnapshotContractTest {
    @Test
    void playerSnapshotCopiesIntegrationDataAndNormalizesOptionalStrings() {
        Map<String, String> source = new HashMap<>();
        source.put("permissions", "{\"rank\":\"vip\"}");

        PlayerSnapshot snapshot = new PlayerSnapshot(
                UUID.randomUUID(), "ExamplePlayer", null, 123L, null, source);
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
                () -> new PlayerSnapshot(null, "Player", "", 0L, "", Map.of()));
        assertThrows(NullPointerException.class,
                () -> new PlayerSnapshot(UUID.randomUUID(), null, "", 0L, "", Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new PlayerSnapshot(UUID.randomUUID(), "  ", "", 0L, "", Map.of()));
    }

    @Test
    void serverSnapshotCopiesCollectionsNormalizesStatusAndClampsOpenSlots() {
        List<UUID> players = new ArrayList<>(List.of(UUID.randomUUID()));
        List<String> tags = new ArrayList<>(List.of("survival"));
        Map<String, String> integrations = new HashMap<>(Map.of("example", "{}"));

        ServerSnapshot snapshot = new ServerSnapshot("survival-1", "127.0.0.1",
                25565, "online", 20, 25, 100L, 200L, null, players, tags, integrations);

        players.clear();
        tags.add("modified");
        integrations.put("modified", "{}");

        assertEquals("ONLINE", snapshot.status());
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
                25566, "future-state", 30, 12, 0L, 0L, "1.21",
                List.of(), List.of(), Map.of());

        assertEquals("UNKNOWN", snapshot.status());
        assertEquals(18, snapshot.openSlots());
    }

    @Test
    void serverSnapshotRejectsInvalidIdentityAndCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new ServerSnapshot(
                " ", "localhost", 25565, "ONLINE", 10, 0, 0L, 0L, "",
                List.of(), List.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new ServerSnapshot(
                "lobby", "localhost", 0, "ONLINE", 10, 0, 0L, 0L, "",
                List.of(), List.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new ServerSnapshot(
                "lobby", "localhost", 25565, "ONLINE", -1, 0, 0L, 0L, "",
                List.of(), List.of(), Map.of()));
    }
}
