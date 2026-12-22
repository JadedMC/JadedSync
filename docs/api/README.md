# JadedSync Developer API

JadedSync exposes a platform-neutral Java API from both the Paper and Velocity
plugin instances. The shared interfaces and immutable snapshot types live in
the standalone `api` Maven module (artifact `net.jadedmc:api`). The API artifact has no platform or Redis implementation dependencies. It is currently built from source rather than published to a remote Maven repository.

## Compile-time dependency

The API artifact is not currently published to a remote Maven repository. To
install just this standalone artifact into your local Maven repository, clone
the JadedSync repository and run:

```shell
mvn --batch-mode --no-transfer-progress -f api/pom.xml install
```

This builds only the API module and requires Java 21 or newer. Then add this
dependency to your integration:

```xml
<dependency>
    <groupId>net.jadedmc</groupId>
    <artifactId>api</artifactId>
    <version>0.1-SNAPSHOT</version>
</dependency>
```

A remote repository and release publication process will be needed before
third-party builds can resolve the artifact without installing it locally.

## Access

Both platform plugin instances implement `JadedSyncProvider`. Obtain the
provider through the platform's plugin manager, then call `getAPI()`; complete
examples for each platform are in [Runtime discovery](#runtime-discovery).

The returned type is `net.jadedmc.jadedsync.api.JadedSync`. Consumers should
depend on `net.jadedmc:api` rather than `common`, platform adapter classes, or the shaded plugin JAR. The `common` module is an internal implementation module. The API is owned by the JadedSync plugin and must not be used after
that plugin shuts down.


## Runtime discovery

The standalone API artifact also contains `JadedSyncProvider`, a small bridge
interface implemented by both platform plugin instances. This lets an
integration obtain the API without compiling against JadedSync's platform
implementation classes.

On Paper, declare JadedSync as a hard dependency in the integrating plugin's
`plugin.yml` so it is loaded first:

```yaml
depend: [JadedSync]
```

Then discover the provider:

```java
import net.jadedmc.jadedsync.api.JadedSync;
import net.jadedmc.jadedsync.api.JadedSyncProvider;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

Plugin plugin = Bukkit.getPluginManager().getPlugin("JadedSync");
if (!(plugin instanceof JadedSyncProvider provider)) {
    throw new IllegalStateException("JadedSync API provider is unavailable");
}
JadedSync api = provider.getAPI();
```

On Velocity, declare the plugin dependency in the integrating plugin's
annotation so Velocity loads JadedSync first:

```java
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;

@Plugin(
    id = "example",
    name = "Example",
    dependencies = {@Dependency(id = "jadedsync")}
)
public final class ExamplePlugin {
    // ...
}
```

Retrieve the provider from Velocity's plugin manager:

```java
import com.velocitypowered.api.proxy.ProxyServer;
import net.jadedmc.jadedsync.api.JadedSync;
import net.jadedmc.jadedsync.api.JadedSyncProvider;

JadedSyncProvider provider = proxyServer.getPluginManager()
    .getPlugin("jadedsync")
    .flatMap(container -> container.getInstance())
    .filter(JadedSyncProvider.class::isInstance)
    .map(JadedSyncProvider.class::cast)
    .orElseThrow(() -> new IllegalStateException("JadedSync API provider is unavailable"));

JadedSync api = provider.getAPI();
```

The integration must still include `net.jadedmc:api` on its compile classpath.
The platform's JadedSync plugin supplies the provider implementation at
runtime. Do not shade a second copy of the API into the integrating plugin;
keep it as a compile-time dependency (for Maven, use `provided` scope).

## Player lookups

All player lookups are asynchronous and return immutable snapshots:

```java
api.players().find(playerId).thenAccept(result ->
    result.ifPresent(player -> {
        String name = player.name();
        String server = player.server();
    })
);

api.players().findByName("ExamplePlayer");
api.players().findAll(List.of(firstId, secondId));
```

Missing players are represented by `Optional.empty()`; batch lookups omit
missing or malformed records. Batch results are immutable, preserve the
first-occurrence order of requested UUIDs, and ignore duplicate UUIDs. Name
matching is case-insensitive. A null UUID (or null UUID collection element)
is rejected synchronously; a null or blank name produces an exceptionally
completed stage.

## Server discovery

```java
api.servers().current();       // Optional<ServerSnapshot>
api.servers().find("survival");
api.servers().findAll();
int online = api.servers().totalOnlinePlayers();
```

On Paper, `current()` describes the backend hosting that plugin instance.
On Velocity, it is empty because a proxy does not represent one backend. On
Paper, `current()` reads live Bukkit player and capacity state and must be
called on the Paper primary thread. The method fails fast with
`IllegalStateException` when called from another thread. `totalOnlinePlayers()`
can be called from any thread. On Paper it returns the instance monitor's latest
cached network-wide count; on Velocity it returns the live number of players
connected to that proxy. These platform-specific sources are intentional: a
Paper backend has the network monitor, while a proxy has the authoritative
live view of its connected players. Server discovery and player counts are
best-effort snapshots and may change immediately after they are read.
`find()` returns `Optional.empty()` for a missing or malformed server record;
`findAll()` skips malformed records. Redis and executor failures still complete
the returned stage exceptionally. The `ServerSnapshot.status()` value is a `ServerStatus` enum: `ONLINE`,
`FULL`, `UNRESPONSIVE`, `CLOSED`, `MAINTENANCE`, or `UNKNOWN`. Unknown or
missing stored values map to `ServerStatus.UNKNOWN`. Paper's live `current()` snapshot reports `FULL` when
the backend has reached its configured positive capacity. `findAll()` includes each Redis backend key at most once and has no
guaranteed ordering.

## Messaging and transfers

```java
api.messaging().sendMessage(playerIds, "Hello from JadedSync!");
api.messaging().connect(playerIds, "lobby");
```

These operations publish versioned messages through the shared Redis
`jadedsync` channel, so they can be invoked from either platform and target
players across the network. A returned `CompletionStage<Void>` completes when
the publish operation has completed; it is not an acknowledgement that every
recipient received the message or completed a transfer. Offline players and
players whose backend is unavailable may not be acted upon.

A single message supports at most 1,000 target UUIDs. Split larger collections
into batches. Empty recipient collections complete successfully without
publishing. Duplicate recipient UUIDs are sent only once, preserving their
first-occurrence order. The 1,000-recipient input limit is checked before
deduplication, so oversized collections are rejected even if they contain
repeated UUIDs. Null recipient collections and elements, null message content, and oversized
recipient collections are rejected synchronously: null references with
`NullPointerException`, and inputs above the 1,000-recipient limit with
`IllegalArgumentException`. A null or blank destination for `connect()`
produces an exceptionally completed stage. Unavailable Redis, publish
failures, and executor saturation are also reported through a failed
completion stage.

## Snapshot semantics

`PlayerSnapshot` and `ServerSnapshot` are immutable records. Their
collections are defensive immutable copies. Server snapshots include the
recorded online player UUIDs, tags, and available integration payloads;
Paper's `current()` snapshot reads the live online player list and current
integration cache. Integration values are serialized JSON strings keyed by
integration identifier; callers can parse them using their preferred JSON
library. Snapshot timestamps use `java.time.Instant`. Player `joinedAt`, server
`startedAt`, and `lastHeartbeat` are converted from the Redis records' Unix
epoch-millisecond values at the platform boundary; callers do not need to
track or convert timestamp units.

## Threading and lifecycle

Redis-backed operations are scheduled on bounded plugin-owned executors.
Callers should not block the Paper main thread or Velocity event thread waiting
for a returned stage. Use continuations or compose stages instead. Non-async
completion callbacks may execute on the thread that completes the stage, so
they must not assume they are running on a platform's main/event thread. Use
the platform scheduler when a callback needs platform-thread access.

The API is owned by the JadedSync plugin. Do not retain it after that plugin is
disabled or shut down. New submissions may fail once shutdown begins. On
Velocity, operations accepted before shutdown normally drain before Redis is
closed; the wait is bounded, so a forced shutdown can abandon queued work if
the timeout expires. On Paper, tasks that have not started when the plugin is
disabled fail their enabled-state check, while tasks already executing may
finish before the shared executor and Redis are closed.

## Legacy Paper API migration

The Paper-only `JadedSyncAPI` facade remains temporarily available, but its
Redis-backed lookups, cached server discovery, player-count access, and
network messaging methods are deprecated for removal. Use the shared API
instead:

| Legacy operation | Shared replacement |
| --- | --- |
| `getCurrentInstance()` | `api.servers().current()` (Paper only; call on the primary thread) |
| `getPlayer(UUID)`, `getPlayer(String)` | `api.players().find(UUID)`, `findByName(String)` |
| `getPlayerAsync(UUID)`, `getPlayerAsync(String)` | The corresponding `find(...)` or `findByName(...)` stage; no extra async wrapper is needed |
| `getPlayers(Collection<UUID>)` | `api.players().findAll(Collection<UUID>)` |
| `getPlayers()` | No equivalent network-wide player scan; use `findAll(Collection<UUID>)` when IDs are known |
| `getPlayersAsync(Collection<UUID>)` | `api.players().findAll(Collection<UUID>)`; the returned stage is already asynchronous |
| `getPlayersAsync()` | No equivalent network-wide player scan |
| `hasPlayer(UUID)`, `hasPlayerAsync(UUID)` | `api.players().find(UUID)` and check whether the returned `Optional` is present |
| `getInstances()`, `getInstancesAsync()` | `api.servers().findAll()` |
| `getPlayerCount()` | `api.servers().totalOnlinePlayers()` |
| `sendMessage(...)` | `api.messaging().sendMessage(...)` |
| `sendToServer(...)`, `summonPlayer(...)`, `summonPlayers(...)` | `api.messaging().connect(...)` |
| `getRedis()` | No replacement; direct Redis access is unsupported |
| `updatePlayerIntegrations(Player)` | No shared replacement; this remains a Paper/integration-specific operation |

The legacy facade's integration registration and lookup helpers remain
platform-specific extension points because the shared API does not yet expose
an integration-management service. New cross-platform integrations should
depend on the standalone API artifact rather than Paper implementation
classes.

## Migration note

The shared `JadedSync` interface is the supported integration surface for the
modernization branch. Breaking changes to the legacy Paper facade are
intentional; integrations should migrate to the shared service interfaces and
immutable snapshot records before that facade is removed.


## Cross-platform integrations

Both Paper and Velocity expose the same integration registry:

```java
import net.jadedmc.jadedsync.api.integration.NetworkIntegration;

NetworkIntegration integration = new NetworkIntegration() {
    @Override
    public String id() {
        return "example";
    }

    @Override
    public void onMessage(String message) {
        // Handle a message published by this integration on either platform.
    }
};

api.integrations().register(integration);
api.integrations().publish("example", "hello network");
```

Integration identifiers are case-sensitive and must begin with a letter or
digit; subsequent characters may include letters, digits, dots, underscores,
hyphens, and colons (maximum 128 characters). Registering a duplicate ID on
the same platform instance is rejected. Registrations are local to that plugin
instance; register the integration independently on each Paper backend or
Velocity proxy that should receive its messages.

Messages use the versioned Redis `integration.message` envelope on the
existing `jadedsync` channel. The publish stage completes when Redis accepts
the publish, not when other servers or proxies process it. Redis Pub/Sub does
not retain messages for offline subscribers. Paper callbacks run on the Paper
primary thread; Velocity callbacks run on JadedSync's bounded API worker.
Callbacks should avoid blocking and must not assume a shared platform thread
model. A failing callback is logged and isolated from other integrations.

This initial shared contract provides registration and cross-platform message
delivery. Platform-specific data collection hooks (such as Bukkit player state
or Velocity connection metadata) are a separate layer, keeping the common API
free of platform classes.


## Integration-owned data

The shared `api.integrations()` registry handles registration and messages.
Use `api.integrationData()` to store each integration's player or backend
payload independently:

```java
api.integrationData().setPlayerData(playerId, "example", "{\\"level\\":42}");
api.integrationData().setServerData("survival-1", "example", "{\\"region\\":\\"eu\\"}");
```

Values must be JSON objects. Player writes and removals are fenced by the
active proxy-issued session token. A stale backend therefore cannot overwrite
or delete data belonging to a player's newer connection. Each integration is
stored as its own Redis hash field, so updating one integration never replaces
another integration's data or the main player record. Session cleanup removes
the per-player integration hash. Server integration fields are stored
separately from heartbeat records and are merged into server snapshots.


### Platform-specific lifecycle hooks

Integrations that need live platform objects can implement the matching optional
extension interface in addition to `NetworkIntegration`:

- Paper: `net.jadedmc.jadedsync.platform.paper.integration.PaperIntegration`
  exposes player join/quit and backend heartbeat hooks, plus player/server
  data collection. All callbacks run on the Paper primary thread.
- Velocity: `net.jadedmc.jadedsync.platform.velocity.integration.VelocityIntegration`
  exposes backend connection/disconnect hooks and player/backend data
  collection. Callbacks run on JadedSync's bounded API worker, and the
  connection hook runs only after Redis has accepted the new session token.

Register these implementations through the same `api.integrations().register(...)`
method. Each platform invokes only its own extension interface, while the
shared message and integration-data contracts remain platform-neutral.
