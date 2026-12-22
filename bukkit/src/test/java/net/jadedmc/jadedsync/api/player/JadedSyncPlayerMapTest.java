package net.jadedmc.jadedsync.api.player;

import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class JadedSyncPlayerMapTest {
    @Test
    void resolvesNamesWithoutCaseSensitivity() {
        final JadedSyncPlayerMap players = new JadedSyncPlayerMap();
        final JadedSyncPlayer player = player(UUID.randomUUID(), "ExampleName");

        players.add(player);

        assertSame(player, players.get("examplename"));
        assertSame(player, players.get("EXAMPLENAME"));
        assertTrue(players.contains("eXaMpLeNaMe"));
    }

    @Test
    void replacingUuidRemovesPreviousName() {
        final JadedSyncPlayerMap players = new JadedSyncPlayerMap();
        final UUID uuid = UUID.randomUUID();
        final JadedSyncPlayer previous = player(uuid, "OldName");
        final JadedSyncPlayer replacement = player(uuid, "NewName");

        players.add(previous);
        players.add(replacement);

        assertNull(players.get("OldName"));
        assertSame(replacement, players.get(uuid));
        assertSame(replacement, players.get("newname"));
        assertEquals(1, players.getPlayers().size());
    }

    @Test
    void duplicateNormalizedNameEvictsPreviousUuidEntry() {
        final JadedSyncPlayerMap players = new JadedSyncPlayerMap();
        final JadedSyncPlayer previous = player(UUID.randomUUID(), "SharedName");
        final JadedSyncPlayer replacement = player(UUID.randomUUID(), "sharedname");

        players.add(previous);
        players.add(replacement);

        assertFalse(players.contains(previous.getUniqueId()));
        assertNull(players.get(previous.getUniqueId()));
        assertSame(replacement, players.get("SHAREDNAME"));
        assertEquals(1, players.getPlayers().size());
    }

    @Test
    void removingStaleObjectDoesNotRemoveReplacement() {
        final JadedSyncPlayerMap players = new JadedSyncPlayerMap();
        final UUID uuid = UUID.randomUUID();
        final JadedSyncPlayer previous = player(uuid, "OldName");
        final JadedSyncPlayer replacement = player(uuid, "NewName");

        players.add(previous);
        players.add(replacement);
        players.remove(previous);

        assertSame(replacement, players.get(uuid));
        assertSame(replacement, players.get("NewName"));
        assertEquals(1, players.getPlayers().size());
    }

    private static JadedSyncPlayer player(final UUID uuid, final String name) {
        return new JadedSyncPlayer(null, new Document("uuid", uuid.toString())
                .append("name", name)
                .toJson());
    }
}
