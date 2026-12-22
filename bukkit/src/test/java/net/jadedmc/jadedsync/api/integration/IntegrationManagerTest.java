package net.jadedmc.jadedsync.api.integration;

import net.jadedmc.jadedsync.api.player.JadedSyncPlayer;
import net.jadedmc.jadedsync.api.server.CurrentInstance;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class IntegrationManagerTest {
    @Test
    void registersAndFindsIntegrationById() {
        final IntegrationManager manager = new IntegrationManager();
        final Integration integration = new TestIntegration("example");

        manager.registerIntegration(integration);

        assertSame(integration, manager.getIntegration("example"));
        assertEquals(1, manager.getIntegrations().size());
    }

    @Test
    void rejectsDuplicateIntegrationIds() {
        final IntegrationManager manager = new IntegrationManager();
        manager.registerIntegration(new TestIntegration("example"));

        assertThrows(IllegalStateException.class,
                () -> manager.registerIntegration(new TestIntegration("example")));
        assertEquals(1, manager.getIntegrations().size());
    }

    @Test
    void integrationIdsAreTrimmedBeforeRegistration() {
        final IntegrationManager manager = new IntegrationManager();
        final Integration integration = new TestIntegration("  example  ");

        manager.registerIntegration(integration);

        assertEquals("example", integration.getId());
        assertSame(integration, manager.getIntegration("example"));
    }

    @Test
    void integrationCollectionIsAnImmutableSnapshot() {
        final IntegrationManager manager = new IntegrationManager();
        final Integration first = new TestIntegration("first");
        manager.registerIntegration(first);

        final var snapshot = manager.getIntegrations();
        manager.registerIntegration(new TestIntegration("second"));

        assertEquals(1, snapshot.size());
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.add(new TestIntegration("third")));
        assertEquals(2, manager.getIntegrations().size());
    }

    private static final class TestIntegration extends Integration {
        private TestIntegration(final String id) {
            super(id);
        }

        @Override
        public String getPlayerIntegration(final JadedSyncPlayer player) {
            return "{}";
        }

        @Override
        public String getServerIntegration(final CurrentInstance serverInstance) {
            return "{}";
        }
    }
}
