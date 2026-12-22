/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.integration;

import net.jadedmc.jadedsync.api.integration.NetworkIntegration;
import net.jadedmc.jadedsync.api.integration.IntegrationMessage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class IntegrationRegistryTest {
    @Test
    void registersFindsAndUnregistersIntegrations() {
        IntegrationRegistry registry = registry();
        NetworkIntegration integration = integration("example", ignored -> {});
        registry.register(integration);

        assertSame(integration, registry.find("example").orElseThrow());
        assertEquals(List.of(integration), registry.all());
        assertTrue(registry.unregister("example"));
        assertFalse(registry.unregister("example"));
        assertTrue(registry.find("example").isEmpty());
    }

    @Test
    void rejectsInvalidAndDuplicateIdentifiers() {
        IntegrationRegistry registry = registry();
        assertThrows(IllegalArgumentException.class, () -> registry.register(integration("bad id", ignored -> {})));
        assertThrows(IllegalArgumentException.class, () -> registry.register(integration("", ignored -> {})));
        registry.register(integration("example", ignored -> {}));
        assertThrows(IllegalStateException.class, () -> registry.register(integration("example", ignored -> {})));
        assertThrows(IllegalArgumentException.class, () -> registry.find("bad id"));
    }

    @Test
    void returnsImmutableRegistrationSnapshot() {
        IntegrationRegistry registry = registry();
        registry.register(integration("example", ignored -> {}));
        List<NetworkIntegration> snapshot = registry.all();

        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        registry.register(integration("second", ignored -> {}));
        assertEquals(1, snapshot.size());
        assertEquals(2, registry.all().size());
    }

    @Test
    void publishesOnlyForRegisteredIntegration() {
        List<IntegrationMessage> published = new ArrayList<>();
        IntegrationRegistry registry = new IntegrationRegistry(message -> {
            published.add(message);
            return CompletableFuture.completedFuture(null);
        }, ignored -> {});
        registry.register(integration("example", ignored -> {}));

        registry.publish("example", "hello").toCompletableFuture().join();

        assertEquals(List.of(new IntegrationMessage("example", "hello")), published);
        assertThrows(CompletionException.class, () -> registry.publish("missing", "hello").toCompletableFuture().join());
    }

    @Test
    void isolatesCallbackFailures() {
        List<String> errors = new ArrayList<>();
        AtomicInteger successfulCalls = new AtomicInteger();
        IntegrationRegistry registry = new IntegrationRegistry(
                ignored -> CompletableFuture.completedFuture(null), errors::add);
        registry.register(integration("broken", ignored -> { throw new IllegalStateException("failure"); }));
        registry.register(integration("healthy", ignored -> successfulCalls.incrementAndGet()));

        registry.dispatchMessage("broken", "one");
        registry.dispatchMessage("healthy", "two");
        registry.dispatchMessage("unknown", "three");

        assertEquals(1, successfulCalls.get());
        assertEquals(1, errors.size());
        assertTrue(errors.getFirst().contains("broken"));
    }

    private static IntegrationRegistry registry() {
        return new IntegrationRegistry(ignored -> CompletableFuture.completedFuture(null), ignored -> {});
    }

    private static NetworkIntegration integration(String id, java.util.function.Consumer<String> callback) {
        return new NetworkIntegration() {
            @Override public String id() { return id; }
            @Override public void onMessage(String message) { callback.accept(message); }
        };
    }
}
