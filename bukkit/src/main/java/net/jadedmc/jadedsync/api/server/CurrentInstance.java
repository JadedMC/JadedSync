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

import eu.cloudnetservice.driver.inject.InjectionLayer;
import eu.cloudnetservice.wrapper.configuration.WrapperConfiguration;
import io.papermc.paper.ServerBuildInfo;
import net.jadedmc.jadedsync.JadedSyncBukkitPlugin;
import net.jadedmc.jadedsync.api.integration.Integration;
import org.bson.Document;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.*;

/**
 * Stores information from the current server instance, as obtained through Redis.
 */
public class CurrentInstance {
    private final JadedSyncBukkitPlugin plugin;
    private String name;
    private final long startTime;
    private InstanceStatus status;
    private final String version;
    private String address;
    private final int port;
    private final Map<String, String> integrations = new HashMap<>();
    private final Collection<String> tags = new ArrayList<>();

    /**
     * Creates the CurrentInstance object.
     * @param plugin Instance of the plugin.
     */
    public CurrentInstance(@NotNull final JadedSyncBukkitPlugin plugin) {
        this.plugin = plugin;

        if(plugin.getServer().getPluginManager().isPluginEnabled("CloudNet-Bridge")) {
            this.name = InjectionLayer.ext().instance(WrapperConfiguration.class).serviceInfoSnapshot().name();
        }
        else {
            this.name = plugin.getConfigManager().getConfig().getString("Server.name");
        }

        this.startTime = System.currentTimeMillis();
        this.status = InstanceStatus.ONLINE;

        ServerBuildInfo info = ServerBuildInfo.buildInfo();
        this.version = info.minecraftVersionId();

        // Get the IP address of the machine it's being run on.
        try(final DatagramSocket socket = new DatagramSocket()){
            socket.connect(InetAddress.getByName("8.8.8.8"), 10002);
            this.address = socket.getLocalAddress().getHostAddress();
        }
        catch (UnknownHostException | SocketException exception) {
            this.address = "0.0.0.0";
        }

        this.port = plugin.getServer().getPort();

        // Load tags.
        if(plugin.getConfigManager().getConfig().contains("Server.tags")) {
            this.tags.addAll(plugin.getConfigManager().getConfig().getStringList("Server.tags"));
        }

        this.updateIntegrations();
    }

    /**
     * Add a tag to the Instance.
     * @param tag Tag to add.
     */
    public void addTag(@NotNull final String tag) {
        this.tags.add(tag);
    }

    /**
     * Gets the address of the machine the instance is running on.
     * @return Instance address.
     */
    public String getAddress() {
        return this.address;
    }

    /**
     * Get the maximum capacity of the Instance.
     * @return Maximum number of players the Instance can hold.
     */
    public int getCapacity() {
        return this.plugin.getServer().getMaxPlayers();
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

    public String getVersion() {
        return this.version;
    }

    /**
     * Get the name of the Instance.
     * @return Instance name.
     */
    public String getName() {
        return this.name;
    }

    /**
     * Get the number of players currently on the Instance.
     * @return Players online.
     */
    public int getOnline() {
        return this.plugin.getServer().getOnlinePlayers().size();
    }

    /**
     * Get the number of slots available for players to join.
     * @return Number of open spots.
     */
    public int getOpenSlots() {
        return Math.max(0, this.getCapacity() - this.getOnline());
    }

    /**
     * Get the port the Instance is running on.
     * @return Port of the Instance.
     */
    public int getPort() {
        return this.port;
    }

    /**
     * Get the time (in milliseconds since epoch) that the server was started.
     * @return Server start time.
     */
    public long getStartTime() {
        return this.startTime;
    }

    /**
     * Gets the current status of the Instance.
     * @return Instance Status.
     */
    public InstanceStatus getStatus() {
        return this.status;
    }

    /**
     * Gets all tags for the instance.
     * @return Instance tags.
     */
    public Collection<String> getTags() {
        return List.copyOf(this.tags);
    }

    /**
     * Get how long (in ms) the server has been up for.
     * @return Server uptime in milliseconds.
     */
    public long getUptime() {
        return System.currentTimeMillis() - this.startTime;
    }

    /**
     * Check if the instance has a given tag.
     * @param tag Tag to check.
     * @return Whether the instance has that tag.
     */
    public boolean hasTag(@NotNull final String tag) {
        return this.tags.contains(tag);
    }

    /**
     * Sends a heartbeat message to Redis, containing various data about the instance.
     */
    public void heartbeat() {
        if (!plugin.getRedis().isSet()) {
            return;
        }

        final Document document = new Document()
                .append("serverName", name)
                .append("status", getStatus().toString())
                .append("online", getOnline())
                .append("capacity", getCapacity())
                .append("heartbeat", System.currentTimeMillis())
                .append("address", getAddress())
                .append("port", getPort())
                .append("startTime", getStartTime())
                .append("version", this.version)
                .append("tags", new ArrayList<>(this.tags));

        // Add all online players to the document.
        final List<String> players = new ArrayList<>();
        for(final Player player : plugin.getServer().getOnlinePlayers()) {
            players.add(player.getUniqueId().toString());
        }
        document.append("players", players);

        // Update integrations
        this.updateIntegrations();
        if (plugin.getAPI() instanceof net.jadedmc.jadedsync.platform.paper.PaperJadedSync paperApi) {
            paperApi.refreshServerIntegrations(this);
        }

        // Store integrations.
        final Document integrationsDocument = new Document();
        // Get data saved from the integration.
        for(final String integration : this.integrations.keySet()) {
            final String json = this.integrations.get(integration);

            // Skip integrations that are empty.
            if(json == null || json.isEmpty()) {
                continue;
            }

            final Document integrationDocument = Document.parse(json);
            integrationsDocument.append(integration, integrationDocument);
        }
        document.append("integrations", integrationsDocument);

        final String json = document.toJson();
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            if (!plugin.isEnabled()) {
                return;
            }
            try {
                plugin.getRedis().set("jadedsync:servers:backend:" + this.name, json);
            }
            catch (RuntimeException exception) {
                plugin.getLogger().warning("Unable to publish instance heartbeat: " + exception.getMessage());
            }
        });
    }

    /**
     * Remove a tag from the Instance.
     * @param tag Tag to remove.
     */
    public void removeTag(@NotNull final String tag) {
        this.tags.remove(tag);
    }

    /**
     * Updates the status of the instance.
     * @param status New Instance Status.
     */
    public void setStatus(final InstanceStatus status) {
        // If the server is closed and empty, shut it down.
        if(status == InstanceStatus.CLOSED && this.getOnline() == 0) {
            plugin.getServer().shutdown();
            return;
        }

        this.status = status;
    }

    /**
     * Updates the cached data for a specific integration.
     * @param integration ID of the integration to update.
     */
    public void updateIntegration(@NotNull final String integrationId) {
        final net.jadedmc.jadedsync.api.integration.Integration integration =
                plugin.getIntegrationManager().getIntegration(integrationId);
        if (integration == null) {
            return;
        }

        this.integrations.put(integration.getId(), readIntegrationData(integration));
    }

    /**
     * Updates the cached data for all integrations independently. A failing
     * integration must not prevent other integrations or the server heartbeat
     * from being refreshed.
     */
    public void updateIntegrations() {
        for (final net.jadedmc.jadedsync.api.integration.Integration integration
                : plugin.getIntegrationManager().getIntegrations()) {
            try {
                this.integrations.put(integration.getId(), readIntegrationData(integration));
            }
            catch (RuntimeException exception) {
                plugin.getLogger().warning("Unable to refresh server integration '"
                        + integration.getId() + "': " + exception.getMessage());
            }
        }
    }

    /**
     * Reads and validates an integration's JSON object before it enters server state.
     * Keeping only validated JSON prevents a bad integration payload from breaking
     * heartbeat serialization later on the asynchronous Redis write path.
     */
    private String readIntegrationData(
            @NotNull final net.jadedmc.jadedsync.api.integration.Integration integration) {
        final String integrationId = integration.getId();
        final String json = Objects.requireNonNull(integration.getServerIntegration(this),
                "Integration '" + integrationId + "' returned null server data");

        if (json.isBlank()) {
            return "{}";
        }

        try {
            Document.parse(json);
        }
        catch (RuntimeException exception) {
            throw new IllegalStateException("Integration '" + integrationId
                    + "' returned invalid server JSON", exception);
        }

        return json;
    }
}