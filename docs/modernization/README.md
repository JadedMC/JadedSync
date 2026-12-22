# JadedSync modernization

This document tracks the compatibility and reliability work planned for JadedSync. The modernization is intentionally allowed to make breaking API and configuration changes; compatibility shims should only be retained where they do not preserve unsafe behavior.

## Goals

1. Make Redis access bounded, observable, and safe to shut down.
2. Keep Bukkit and Velocity APIs off Redis subscriber threads and other inappropriate execution contexts.
3. Replace ad-hoc message parsing with a versioned, validated protocol.
4. Make server/player state consistent under concurrent updates.
5. Expose a small, documented API shared by the Paper and Velocity adapters.
6. Establish reproducible builds and automated tests for shared behavior.

## Confirmed findings from the initial source pass

- Both platform Redis implementations configure Jedis with `maxTotal = Integer.MAX_VALUE`. This removes a useful resource bound rather than providing meaningful scalability.
- Both Redis subscribers are started with an unmanaged raw `Thread`; there is no retained thread/subscription handle or explicit stop/reconnect lifecycle in these classes.
- The Bukkit subscriber invokes Bukkit-facing operations while processing Redis messages, including player lookup and plugin messaging. Those operations need to be marshalled through the platform scheduler.
- The Velocity subscriber registers and unregisters backend servers directly from the Redis callback.
- The Velocity subscriber also issues a Redis `GET` from the same Jedis connection currently executing `SUBSCRIBE`. Redis Pub/Sub connections are dedicated to subscription traffic; metadata reads must use a separate pooled connection.
- Messages are parsed with positional `String.split(" ")` arrays and are consumed without validating argument counts or UUID/document contents. Payloads containing spaces and malformed messages are fragile.
- The Bukkit module targets Paper 26.3, which requires Java 25. Its prior compiler configuration declared source/target 25 but overrode the compiler release to 17, while the root parent declared 21. The Bukkit compiler release has now been aligned to 25; Velocity remains on the parent Java 21 baseline.
- BSON is pinned once in the Java 21-compatible `common` module. BoostedYAML is now aligned to 1.3.7 through one parent-POM property.
- The Redis subscriber implementations duplicate connection and subscription behavior while exposing different Redis operations.

## Implementation sequence

### Phase 1 — build and boundaries
- Choose and document one supported JDK baseline based on the actual Paper/Velocity APIs and source syntax.
- Centralize dependency versions and compiler configuration in the Maven parent.
- Introduce shared, platform-neutral protocol and data model code without importing Bukkit or Velocity types.
- Keep platform adapters responsible for scheduling and platform API calls.

### Phase 2 — Redis lifecycle and execution
- Use a bounded Jedis pool with explicit connection, socket, and borrow timeouts.
- Give the subscriber an owned lifecycle (start, stop, join/await) and a dedicated subscription connection.
- Keep subscription callbacks short; decode/validate then dispatch work to a platform-owned executor/scheduler.
- Close the pool and stop executors/subscribers during plugin shutdown.
- Replace `KEYS` scans with cursor-based `SCAN` and bounded iteration.

### Phase 3 — protocol and state
- Introduce a versioned message envelope with a message type and structured payload. (Initial v1 envelope implemented in both platform adapters.)
- Validate every inbound payload and reject unknown versions/types without crashing the subscriber. (Initial validation and typed dispatch implemented.)
- Make server/player state immutable or defensively copied at API boundaries.
- Use atomic/concurrent state where asynchronous updates are required; avoid unsynchronized mutable counters.
- Make player lookup maps maintain both UUID and normalized-name indexes consistently.

### Phase 4 — public API and verification
- Publish a platform-neutral API for messaging, player lookup, and server discovery.
- Add unit tests for protocol validation, serialization, player indexes, and server state.
- Add integration tests for Redis reconnect/shutdown and cross-platform message behavior.
- Build both artifacts in CI against the selected JDK and supported platform API versions.

## Acceptance criteria

- No unbounded Redis connection pool.
- No Bukkit or Velocity API calls from Redis subscriber callbacks.
- Subscriber shutdown is deterministic and does not leave plugin-owned threads running.
- Malformed or unsupported messages cannot terminate the subscriber loop.
- No production `KEYS` command for server discovery.
- Shared behavior is covered by tests, and both platform artifacts build from a clean checkout.
- API and configuration changes are documented with migration examples.

## Current status

The first implementation slice is committed on the `modernization` branch:

- Both Jedis pools are bounded and now have finite connection-borrow and connection-establishment timeouts (2 seconds).
- Both subscriber implementations retain their subscription/thread handles, retry after disconnects, and expose explicit close methods.
- Bukkit message handling is dispatched to the Bukkit scheduler; malformed command shapes and UUIDs are rejected without terminating the subscriber.
- Velocity metadata reads use a separate pooled connection, and server registration changes run through the Velocity scheduler.
- Bukkit instance-monitor tasks and its dedicated executor are stopped on close. Server and player discovery use cursor-based `SCAN`, and the cached player count is atomic.
- Plugin shutdown closes owned resources, and the Velocity disconnect listener queues Redis deletion away from the event thread.
- Server metadata parsing now has defaults for missing legacy fields, and player join completion checks that the player and plugin are still active.
- Player UUID/name index mutations are synchronized to keep the two indexes consistent.

### Redis message protocol v1

All messages on the `jadedsync` Pub/Sub channel are now JSON envelopes with this shape:

```json
{
  "version": 1,
  "type": "player.message",
  "payload": {
    "uuids": ["00000000-0000-0000-0000-000000000000"],
    "message": "Hello from another server"
  }
}
```

Supported message types in this implementation:

| Type | Payload fields | Consumer |
| --- | --- | --- |
| `player.message` | `uuids` (string array), `message` | Bukkit |
| `player.connect` | `uuids` (string array), `server` | Bukkit |
| `instance.status` | `name`, `status` | Target Bukkit backend |
| `integration.message` | `integration`, `message` | Bukkit integration |
| `server.register` / `server.unregister` | `name`, `address`, `port` | Velocity |

**Breaking migration:** old space-delimited messages (for example, `message <uuid> <text>`, `connect <uuid> <server>`, `proxy register <name>`, and `integration <id> <text>`) are no longer accepted. Any external plugin or service publishing directly to the `jadedsync` channel must emit the v1 JSON envelope. The public `Integration.publish` and `JadedSyncAPI` message/transfer methods now emit v1 automatically.

Still outstanding:

- A formal external protocol schema and test vectors should be added. Initial JUnit 5 tests cover round trips, malformed/unsupported envelopes, UTF-8 size limits, defensive payload access, and UUID-list validation (maximum 1,000 targets).
- Redis connection establishment and socket reads now have a finite 2-second timeout on both platform pools. These are currently fixed defaults; exposing validated configuration and operational metrics remains future work.
- The Paper/Bukkit compiler release is aligned to Java 25 and Velocity retains Java 21. Both platform modules use BoostedYAML 1.3.7 from one parent-POM property.
- The shared `common` module owns the Redis v1 envelope and its JUnit 5 tests; Bukkit and Velocity import that one implementation. The public API audit has begun: player discovery now uses the Redis SCAN wrapper, malformed cached player records are skipped, and player serialization preserves the server recorded on the player object. The Bukkit command audit found asynchronous Redis lookups sending chat replies directly from worker threads; command replies now marshal onto the server thread and guard against plugin shutdown/player disconnect. The integration registry now uses a concurrent map, returns immutable snapshots, rejects duplicate IDs, and validates integration IDs at construction. Integration Pub/Sub publication is asynchronous. Bukkit asynchronous API lookups now use a plugin-owned bounded executor that is shut down before Redis; player integration state uses a concurrent map, persisted player server metadata is refreshed when the player joins a backend, and the LuckPerms integration now safely handles an unloaded user and serializes JSON through BSON.
- The first GitHub Actions verification run compiled the shared module and passed all 6 protocol tests, then failed during Paper shading because Maven Shade Plugin 3.6.0 could not parse Java 25 class files (major version 69). Both platform modules have since been moved to Shade Plugin 3.6.1 via one parent-POM property, and class minimization is explicitly disabled in both shade configurations to avoid unnecessary bytecode analysis. Subsequent CI runs found a Jedis 6 constructor mismatch in the new timeout configuration; both platform pools now use the supported Jedis 6 constructor with a 2-second timeout. The next CI run compiled the common module and all 6 protocol tests, and the Paper module compiled and shaded successfully. Velocity compilation then exposed a missing logger accessor on the plugin class; this has been corrected by exposing the injected SLF4J logger through `getLogger()`. A clean full build subsequently completed successfully on commit `76741c5f`; later executor, integration, and player-state changes have their own CI runs, with the newest changes still being verified.
- The full Maven verification workflow passed on commit `83cba6e0`, including the common module tests and both platform artifacts. Later commits have also passed individually for the plugin-owned instance lookup executor (`b9e2994f`) and bounded Velocity Redis message queue (`1889b68f`). The subsequent Bukkit executor changes are in CI; re-run/confirm verification against the latest branch head before treating this slice as fully validated.
- The public API audit now routes asynchronous instance lookups, Bukkit Redis publishes, and player-data writes through the plugin-owned bounded executor. Velocity Redis message processing uses a single worker with a 512-task bounded queue, so overload is rejected and logged instead of accumulating an unbounded backlog. UUID player lookup now uses one Redis GET rather than EXISTS followed by GET, avoiding a round trip and the deletion race between those calls; missing or malformed cached records return null and are logged. The Bukkit instance monitor now also uses a bounded two-worker executor with a 128-task queue, preventing Redis scans from accumulating without limit during slowdowns. Redis deletion and cached-player existence checks now safely handle disabled, absent, or closed Redis connections. Player deserialization tolerates older records that omit integration data or optional skin/join-time fields while still rejecting records missing required identity fields.
- Cached player discovery now reads values in bounded batches of 256 using Redis `MGET`, replacing the previous one-GET-per-player pattern while retaining cursor-based key discovery.
- Player join lookups now carry a per-session token. Disconnect invalidates the token, and a delayed Redis result cannot install an old player object after the same UUID reconnects.
- Player integration data is now validated when an integration callback returns, rather than failing later during asynchronous player serialization. Blank callback results normalize to an empty JSON object; null or malformed JSON fails immediately with the integration ID in the exception. Single-integration updates now perform one registry lookup instead of a contains-then-get sequence.
- Persistence ordering is now coordinated per UUID across all `JadedSyncPlayer` objects in a single Paper process. It does not yet arbitrate writes across separate backend processes; that requires a distributed Redis-side concurrency strategy and remains an explicit follow-up.
- The Velocity disconnect listener currently queues an unconditional deletion of `jadedsync:players:<uuid>`. Because that deletion runs asynchronously and backend writes are issued by separate processes, it can race with a reconnect or a final backend write. This key is therefore an active-session cache rather than durable offline storage. Cross-backend arbitration must fence both writes and disconnect cleanup with the same proxy-issued session token, using atomic Redis comparisons.
- `JadedSyncPlayerMap` now enforces a one-to-one UUID/name index: replacing a UUID removes its previous name, and a normalized-name collision evicts the stale UUID entry. Focused tests cover case-insensitive lookup, UUID replacement, duplicate-name eviction, and stale-object removal.
- Player persistence now uses a plugin-wide coordinator keyed by UUID, so detached `JadedSyncPlayer` objects in the same Paper process share one revision sequence. Stale queued snapshots are discarded, rejected submissions do not invalidate an earlier accepted snapshot, and per-player Redis writes are serialized without holding the revision lock during network I/O. Per-player coordinator state is removed when its pending writes finish, avoiding an unbounded UUID-state cache. This is process-local ordering; cross-backend distributed write arbitration remains future work.
- `PlayerPersistenceCoordinator` now has an injectable writer/executor seam, with Paper-module unit tests for stale queued snapshots, executor rejection rollback, independent UUIDs, and recovery after a failed Redis write. These tests exercise the ordering logic without requiring a live Paper server or Redis instance.

### Distributed player-session fencing implementation slice

The shared protocol module now defines a validated `PlayerSession` value and a `readPlayerSession` parser for the planned `player.session` notification payload (`uuid`, opaque `token`, and target `backend`). The parser rejects malformed UUIDs, blank/oversized tokens, whitespace in tokens, and blank/oversized backend names. Unit tests cover valid and invalid payloads. This is protocol groundwork only: Velocity does not yet issue session tokens, Paper does not yet consume them, and Redis writes/deletes are not yet fenced.

### Distributed player-session fencing design

The next persistence change must fence writes by the *current backend connection*, not merely by UUID or proxy login. A fresh opaque token is required for every successful Velocity `ServerConnectedEvent`, including backend transfers. Reusing a login-wide token would allow a delayed write from the previous Paper backend to pass after a server switch.

The intended flow is:

1. Velocity creates a cryptographically unpredictable session token for the player/backend connection and records the target backend name.
2. A Redis Lua operation atomically installs the active session token and publishes a versioned `player.session` event containing the UUID, token, and target backend. Publishing must occur only after the active token is installed.
3. Paper accepts the event only when its configured instance name matches the target backend. It associates the token with the currently loaded `JadedSyncPlayer`, or retains it briefly as pending join state if the player object has not finished loading. A late session event triggers a fresh persistence snapshot.
4. Every Paper player write uses a Redis Lua compare-and-set operation that writes the player record only when the active session token still matches. The token is captured in the player object when that backend connection becomes active; old objects must never look up and adopt a newer token during a write.
5. Velocity disconnect cleanup uses a second compare-and-delete script. It removes the session and active player cache only if the token being disconnected is still current, so a delayed old disconnect cannot delete a newer connection's record.
6. Session transitions and disconnect cleanup must be ordered per UUID on the proxy side. A bounded, per-player serialized task chain (or an equivalent atomic generation protocol) is required; an unordered executor could let an older session-install operation overtake a newer one.

The player Redis key remains an active-session cache, not durable offline storage. A missing/expired session token must fail closed (skip the write). Lease expiry and renewal need an explicit policy before TTLs are introduced; a TTL without token-checked renewal could silently disable persistence for an otherwise active player. Pub/Sub is only a notification mechanism, not the authority: Redis session state and Lua comparisons are authoritative, and Paper must be able to recover the active token from Redis after subscriber reconnects.

Implementation is intentionally not claimed complete yet. The Velocity event ordering, Paper join/session handoff, Redis script atomicity, shutdown behavior, and stale disconnect races need tests before replacing the current unconditional write/delete paths.


- Redis-backed integration tests, broader player/server model tests, and a formal external protocol schema remain outstanding. The current execution environment has Java 21 but no Maven, and cannot resolve GitHub for a local checkout.

This remains a partial modernization, not a release-ready build. Revalidate every change against the full source tree and both platform APIs before merging.
