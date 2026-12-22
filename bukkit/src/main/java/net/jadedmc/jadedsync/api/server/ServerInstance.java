/*
 * This file is part of JadedSync, licensed under the MIT License.
 *
 *  Copyright (c) JadedMC
 *  Copyright (c) contributors
 *
 *  Permission is hereby granted, free of charge, to any person obtaining a copy
 *  of this software and associated documentation files (the "Software"), to deal
 *  in the Software without restriction, including without limitation the rights
 *  to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 *  copies of the Software, and to permit persons to whom the Software is
 *  furnished to do so, subject to the following conditions:
 *
 *  The above copyright notice and this permission notice shall be included in all
 *  copies or substantial portions of the Software.
 *
 *  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 *  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 *  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 *  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 *  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 *  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 *  SOFTWARE.
 */
package net.jadedmc.jadedsync.api.server;

import net.jadedmc.jadedsync.api.ServerHeartbeat;
import org.bson.Document;
import org.jetbrains.annotations.NotNull;

import java.util.*;

/**
 * Stores information from a server instance, as obtained through Redis.
 */
public class ServerInstance {
    private final String name;
    private final int online;
    private final int capacity;
    private final InstanceStatus status;
    private final long lastHeartbeat;
    private final String version;
    private final String address;
    private final int port;
    private final long startTime;
    private final List<UUID> players = new ArrayList<>();
    private final Map<String, String> integrations = new HashMap<>();
    private final Collection<String> tags;

    private static int integerValue(final Object value, final int fallback) {
        if (!(value instanceof Number number)) return fallback;
        final double numeric = number.doubleValue();
        if (!Double.isFinite(numeric) || numeric < Integer.MIN_VALUE || numeric > Integer.MAX_VALUE) {
            return fallback;
        }
        return number.intValue();
    }

    private static long longValue(final Object value, final long fallback) {
        if (!(value instanceof Number number)) return fallback;
        if (number instanceof Double || number instanceof Float) {
            final double numeric = number.doubleValue();
            if (!Double.isFinite(numeric) || numeric < Long.MIN_VALUE || numeric >= 0x1.0p63) {
                return fallback;
            }
        }
        return number.longValue();
    }

    /**
     * Creates an instance with a given BSON document.
     * @param document Document to create instance with.
     */
    public ServerInstance(@NotNull final Document document) {
        this.name = Objects.requireNonNullElse(document.getString("serverName"), "unknown");
        this.online = Math.max(0, integerValue(document.get("online"), 0));
        this.capacity = Math.max(0, integerValue(document.get("capacity"), 0));
        this.version = Objects.requireNonNullElse(document.getString("version"), "unknown");
        this.address = Objects.requireNonNullElse(document.getString("address"), "0.0.0.0");
        this.port = integerValue(document.get("port"), 0);
        this.lastHeartbeat = longValue(document.get("heartbeat"), 0L);
        this.startTime = longValue(document.get("startTime"), 0L);

        final List<?> documentTags = document.getList("tags", Object.class);
        if (documentTags == null) {
            this.tags = Set.of();
        }
        else {
            final Set<String> validTags = new HashSet<>();
            for (final Object tag : documentTags) {
                if (tag instanceof String value && !value.isBlank()) {
                    validTags.add(value);
                }
            }
            this.tags = Set.copyOf(validTags);
        }

        final String statusName = document.getString("status");
        if (ServerHeartbeat.isStale(lastHeartbeat, System.currentTimeMillis())) {
            this.status = InstanceStatus.UNRESPONSIVE;
        }
        else if (capacity > 0 && online >= capacity) {
            this.status = InstanceStatus.FULL;
        }
        else {
            InstanceStatus parsedStatus;
            try {
                parsedStatus = statusName == null ? InstanceStatus.ONLINE : InstanceStatus.valueOf(statusName);
            }
            catch (IllegalArgumentException exception) {
                parsedStatus = InstanceStatus.ONLINE;
            }
            this.status = parsedStatus;
        }

        // Load online players. Ignore malformed legacy entries instead of failing
        // the entire server discovery response.
        final List<?> documentPlayers = document.getList("players", Object.class);
        if (documentPlayers != null) {
            for (final Object value : documentPlayers) {
                if (!(value instanceof String uuid)) {
                    continue;
                }
                try {
                    players.add(UUID.fromString(uuid));
                }
                catch (RuntimeException ignored) {
                    // Ignore invalid UUID values in persisted server metadata.
                }
            }
        }

        // Load integration payloads when present.
        final Object integrationsValue = document.get("integrations");
        final Document integrationsDocument = integrationsValue instanceof Document value ? value : null;
        if (integrationsDocument != null) {
            for (final String integration : integrationsDocument.keySet()) {
                final Object integrationValue = integrationsDocument.get(integration);
                if (!integration.isBlank() && integrationValue instanceof Document integrationDocument) {
                    this.integrations.put(integration, integrationDocument.toJson());
                }
            }
        }
    }

    /**
     * Create an Instance with a JSON String.
     * Does so by creating a BSON document with the JSON.
     * @param json JSON to create instance with.
     */
    public ServerInstance(@NotNull final String json) {
        this(Document.parse(json));
    }

    /**
     * Gets the address of the machine the instance is running on.
     * @return Instance address.
     */
    public String getAddress() {
        return address;
    }

    /**
     * Get the maximum capacity of the Instance.
     * @return Maximum number of players the Instance can hold.
     */
    public int getCapacity() {
        return capacity;
    }

    /**
     * Deletes saved data from a specific integration.
     * @param integration ID of the integration to delete.
     */
    public void deleteIntegration(@NotNull final String integration) {
        this.integrations.remove(integration);
    }

    /**
     * Gets the Json data being cached by a given integration.
     * @param integration Integration to get the data of.
     * @return Json data.
     */
    public String getIntegration(@NotNull final String integration) {
        if(this.integrations.containsKey(integration)) {
            return this.integrations.get(integration);
        }

        return "";
    }

    /**
     * Returns an immutable snapshot of all integration payloads stored for this
     * server instance.
     * @return Integration JSON keyed by integration identifier.
     */
    public Map<String, String> getIntegrations() {
        return Map.copyOf(this.integrations);
    }

    /**
     * Get the last time (in ms since epoch) that the Instance sent a heartbeat message.
     * @return Last time a heartbeat message was sent.
     */
    public long getLastHeartbeat() {
        return lastHeartbeat;
    }

    /**
     * Get the name of the Instance.
     * @return Instance name.
     */
    public String getName() {
        return name;
    }

    /**
     * Get the number of players currently on the Instance.
     * @return Players online.
     */
    public int getOnline() {
        return online;
    }

    /**
     * Get the number of slots available for players to join.
     * @return Number of open spots.
     */
    public int getOpenSlots() {
        return Math.max(0, getCapacity() - getOnline());
    }

    /**
     * Get a list of all players online on the instance.
     * @return Players on the instance.
     */
    public List<UUID> getPlayers() {
        return List.copyOf(this.players);
    }

    /**
     * Get the port the Instance is running on.
     * @return Port of the Instance.
     */
    public int getPort() {
        return port;
    }

    /**
     * Get the time (in milliseconds since epoch) that the server was started.
     * @return Server start time.
     */
    public long getStartTime() {
        return startTime;
    }

    /**
     * Gets the current status of the Instance.
     * @return Instance Status.
     */
    public InstanceStatus getStatus() {
        return status;
    }

    /**
     * Gets all tags for the instance.
     * @return Instance tags.
     */
    public Collection<String> getTags() {
        return this.tags;
    }

    /**
     * Get how long (in ms) the server has been up for.
     * @return Server uptime in milliseconds.
     */
    public long getUptime() {
        return System.currentTimeMillis() - this.startTime;
    }

    /**
     * Get the full version the server is running, as a String.
     * @return String form of the server version.
     */
    public String getVersion() {
        return this.version;
    }

    /**
     * Check if the instance has a given tag.
     * @param tag Tag to check.
     * @return Whether the instance has that tag.
     */
    public boolean hasTag(@NotNull final String tag) {
        return this.tags.contains(tag);
    }
}