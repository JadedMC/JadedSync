/*
 * This file is part of JadedSync, licensed under the MIT License.
 */
package net.jadedmc.jadedsync.integration;

import net.jadedmc.jadedsync.api.integration.NetworkIntegration;
import net.jadedmc.jadedsync.api.integration.IntegrationMessage;
import net.jadedmc.jadedsync.api.integration.IntegrationService;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

/** Shared, thread-safe integration registry used by the Paper and Velocity adapters. */
public final class IntegrationRegistry implements IntegrationService {
    private static final String ID_PATTERN = "[A-Za-z0-9][A-Za-z0-9._:-]{0,127}";

    private final Map<String, NetworkIntegration> integrations = new ConcurrentHashMap<>();
    private final Function<IntegrationMessage, CompletionStage<Void>> publisher;
    private final Consumer<String> errorLogger;

    public IntegrationRegistry(final Function<IntegrationMessage, CompletionStage<Void>> publisher,
                               final Consumer<String> errorLogger) {
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.errorLogger = Objects.requireNonNull(errorLogger, "errorLogger");
    }

    @Override
    public void register(final NetworkIntegration integration) {
        Objects.requireNonNull(integration, "integration");
        final String id = validateId(integration.id());
        if (integrations.putIfAbsent(id, integration) != null) {
            throw new IllegalStateException("An integration with ID '" + id + "' is already registered");
        }
    }

    @Override
    public boolean unregister(final String integrationId) {
        return integrations.remove(validateId(integrationId)) != null;
    }

    @Override
    public Optional<NetworkIntegration> find(final String integrationId) {
        return Optional.ofNullable(integrations.get(validateId(integrationId)));
    }

    @Override
    public List<NetworkIntegration> all() {
        return List.copyOf(integrations.values());
    }

    @Override
    public CompletionStage<Void> publish(final String integrationId, final String message) {
        final String id = validateId(integrationId);
        Objects.requireNonNull(message, "message");
        if (!integrations.containsKey(id)) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Integration '" + id + "' is not registered"));
        }
        try {
            return Objects.requireNonNull(publisher.apply(new IntegrationMessage(id, message)),
                    "publisher returned null");
        }
        catch (RuntimeException exception) {
            return CompletableFuture.failedFuture(exception);
        }
    }

    /** Delivers a received message. Intended for platform adapters, not API consumers. */
    public void dispatchMessage(final String integrationId, final String message) {
        final String id;
        try {
            id = validateId(integrationId);
            Objects.requireNonNull(message, "message");
        }
        catch (RuntimeException exception) {
            errorLogger.accept("Ignoring invalid integration message: " + exception.getMessage());
            return;
        }

        final NetworkIntegration integration = integrations.get(id);
        if (integration == null) return;
        try {
            integration.onMessage(message);
        }
        catch (RuntimeException exception) {
            errorLogger.accept("Integration '" + id + "' failed while handling a message: "
                    + exception.getMessage());
        }
    }

    private static String validateId(final String value) {
        if (value == null || !value.matches(ID_PATTERN)) {
            throw new IllegalArgumentException("Integration ID must match " + ID_PATTERN);
        }
        return value;
    }
}
