# JadedSync Developer API

JadedSync exposes a platform-neutral Java API from both the Paper and Velocity
plugin instances. The shared interfaces and immutable snapshot types live in
the `common` module.

## Access

On Paper:

```java
JadedSync api = jadedSyncPlugin.getAPI();
```

On Velocity:

```java
JadedSync api = jadedSyncPlugin.getAPI();
```

The returned type is `net.jadedmc.jadedsync.api.JadedSync`. Consumers should
depend on this interface and the shared API types rather than platform adapter
classes. The API is owned by the JadedSync plugin and must not be used after
that plugin shuts down.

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
best-effort snapshots and may change immediately after they are read. The
status string uses `ONLINE`, `FULL`, `UNRESPONSIVE`, `CLOSED`, or
`MAINTENANCE` for known backend states; `UNKNOWN` represents an absent or
unrecognized status. Paper's live `current()` snapshot reports `FULL` when
the backend has reached its configured positive capacity. `findAll()` has no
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
repeated UUIDs. Null object references are rejected synchronously with
`NullPointerException`. Invalid textual values, oversized recipient
collections, unavailable Redis, publish failures, and executor saturation are
reported through a failed completion stage.

## Snapshot semantics

`PlayerSnapshot` and `ServerSnapshot` are immutable records. Their
collections are defensive immutable copies. Server snapshots include the
recorded online player UUIDs, tags, and available integration payloads;
Paper's `current()` snapshot reads the live online player list and current
integration cache. Integration values are serialized JSON strings keyed by
integration identifier; callers can parse them using their preferred JSON
library. Snapshot timestamps are Unix epoch milliseconds.

## Threading and lifecycle

Redis-backed operations are scheduled on bounded plugin-owned executors.
Callers should not block the Paper main thread or Velocity event thread waiting
for a returned stage. Use continuations or compose stages instead. Non-async
completion callbacks may execute on the thread that completes the stage, so
they must not assume they are running on a platform's main/event thread. Use
the platform scheduler when a callback needs platform-thread access.

The API is owned by the JadedSync plugin. Do not retain it after that plugin is
disabled or shut down. Operations submitted during shutdown may fail rather
than wait indefinitely.

## Migration note

This API is the new supported integration surface for the modernization
branch. The legacy platform-specific API is not the compatibility contract for
this interface; integrations should migrate to the shared service interfaces
and snapshot records.
