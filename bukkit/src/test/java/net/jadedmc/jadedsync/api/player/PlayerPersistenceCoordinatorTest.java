/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.api.player;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerPersistenceCoordinatorTest {

    @Test
    void staleQueuedSnapshotCannotOverwriteNewerSnapshot() {
        final QueueExecutor executor = new QueueExecutor();
        final Map<UUID, String> stored = new HashMap<>();
        final UUID playerId = UUID.randomUUID();
        final PlayerPersistenceCoordinator coordinator = coordinator(executor, stored);

        coordinator.persist(playerId, "older");
        coordinator.persist(playerId, "newer");

        executor.runLast();
        executor.runNext();

        assertEquals("newer", stored.get(playerId));
    }

    @Test
    void rejectedNewerSubmissionDoesNotInvalidateAcceptedSnapshot() {
        final QueueExecutor executor = new QueueExecutor();
        final Map<UUID, String> stored = new HashMap<>();
        final UUID playerId = UUID.randomUUID();
        final PlayerPersistenceCoordinator coordinator = coordinator(executor, stored);

        coordinator.persist(playerId, "accepted");
        executor.rejectNext = true;
        coordinator.persist(playerId, "rejected");

        executor.runNext();

        assertEquals("accepted", stored.get(playerId));
    }

    @Test
    void differentPlayersCanPersistIndependently() {
        final QueueExecutor executor = new QueueExecutor();
        final Map<UUID, String> stored = new HashMap<>();
        final UUID firstPlayer = UUID.randomUUID();
        final UUID secondPlayer = UUID.randomUUID();
        final PlayerPersistenceCoordinator coordinator = coordinator(executor, stored);

        coordinator.persist(firstPlayer, "first");
        coordinator.persist(secondPlayer, "second");

        executor.runLast();
        executor.runNext();

        assertEquals("first", stored.get(firstPlayer));
        assertEquals("second", stored.get(secondPlayer));
    }

    @Test
    void failedWriteDoesNotPreventLaterPersistence() {
        final QueueExecutor executor = new QueueExecutor();
        final Map<UUID, String> stored = new HashMap<>();
        final UUID playerId = UUID.randomUUID();
        final boolean[] failFirstWrite = {true};
        final PlayerPersistenceCoordinator coordinator = new PlayerPersistenceCoordinator(
                executor,
                (id, json) -> {
                    if (failFirstWrite[0]) {
                        failFirstWrite[0] = false;
                        throw new IllegalStateException("simulated Redis failure");
                    }
                    stored.put(id, json);
                },
                () -> true,
                ignored -> { }
        );

        coordinator.persist(playerId, "failed");
        executor.runNext();
        coordinator.persist(playerId, "recovered");
        executor.runNext();

        assertEquals("recovered", stored.get(playerId));
        assertTrue(executor.isEmpty());
    }

    private static PlayerPersistenceCoordinator coordinator(QueueExecutor executor, Map<UUID, String> stored) {
        return new PlayerPersistenceCoordinator(executor, stored::put, () -> true, ignored -> { });
    }

    private static final class QueueExecutor implements Executor {
        private final Queue<Runnable> tasks = new ArrayDeque<>();
        private boolean rejectNext;

        @Override
        public void execute(Runnable command) {
            if (rejectNext) {
                rejectNext = false;
                throw new RejectedExecutionException("simulated queue saturation");
            }
            tasks.add(command);
        }

        private void runNext() {
            tasks.remove().run();
        }

        private void runLast() {
            final Runnable last = ((ArrayDeque<Runnable>) tasks).removeLast();
            last.run();
        }

        private boolean isEmpty() {
            return tasks.isEmpty();
        }
    }
}
