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
| `player.session` | `uuid`, `token`, `backend` | Paper (internal session fencing) |

**Breaking migration:** old space-delimited messages (for example, `message <uuid> <text>`, `connect <uuid> <server>`, `proxy register <name>`, and `integration <id> <text>`) are no longer accepted. Any external plugin or service publishing directly to the `jadedsync` channel must emit the v1 JSON envelope. The public `Integration.publish` and `JadedSyncAPI` message/transfer methods now emit v1 automatically.

Still outstanding:

- The external protocol contract is now documented in `docs/protocol/README.md`, with a JSON Schema and shared v1 fixtures for all seven message types. A JUnit fixture test decodes and round-trips every documented message; protocol unit tests also cover malformed/unsupported envelopes, UTF-8 size limits, defensive payload access, session validation, and UUID-list validation (maximum 1,000 targets).
- Redis connection establishment and socket reads now have a finite 2-second timeout on both platform pools. These are currently fixed defaults; exposing validated configuration and operational metrics remains future work.
- The Paper/Bukkit compiler release is aligned to Java 25 and Velocity retains Java 21. Both platform modules use BoostedYAML 1.3.7 from one parent-POM property.
- The shared `common` module owns the Redis v1 envelope and its JUnit 5 tests; Bukkit and Velocity import that one implementation. The public API audit has begun: player discovery now uses the Redis SCAN wrapper, malformed cached player records are skipped, and player serialization preserves the server recorded on the player object. The Bukkit command audit found asynchronous Redis lookups sending chat replies directly from worker threads; command replies now marshal onto the server thread and guard against plugin shutdown/player disconnect. The integration registry now uses a concurrent map, returns immutable snapshots, rejects duplicate IDs, and validates integration IDs at construction. Integration Pub/Sub publication is asynchronous. Bukkit asynchronous API lookups now use a plugin-owned bounded executor that is shut down before Redis; player integration state uses a concurrent map, persisted player server metadata is refreshed when the player joins a backend, and the LuckPerms integration now safely handles an unloaded user and serializes JSON through BSON.
- The first GitHub Actions verification run compiled the shared module and passed all 6 protocol tests, then failed during Paper shading because Maven Shade Plugin 3.6.0 could not parse Java 25 class files (major version 69). Both platform modules have since been moved to Shade Plugin 3.6.1 via one parent-POM property, and class minimization is explicitly disabled in both shade configurations to avoid unnecessary bytecode analysis. Subsequent CI runs found a Jedis 6 constructor mismatch in the new timeout configuration; both platform pools now use the supported Jedis 6 constructor with a 2-second timeout. The next CI run compiled the common module and all 6 protocol tests, and the Paper module compiled and shaded successfully. Velocity compilation then exposed a missing logger accessor on the plugin class; this has been corrected by exposing the injected SLF4J logger through `getLogger()`. A clean full build subsequently completed successfully on commit `76741c5f`; later executor, integration, and player-state changes have their own CI runs, with the newest changes still being verified.
- The full Maven verification workflow passed on commit `83cba6e0`, including the common module tests and both platform artifacts. Later commits have also passed individually for the plugin-owned instance lookup executor (`b9e2994f`) and bounded Velocity Redis message queue (`1889b68f`). The subsequent Bukkit executor changes are in CI; re-run/confirm verification against the latest branch head before treating this slice as fully validated.
- The public API audit now routes asynchronous instance lookups, Bukkit Redis publishes, and player-data writes through the plugin-owned bounded executor. Velocity Redis message processing uses a single worker with a 512-task bounded queue, so overload is rejected and logged instead of accumulating an unbounded backlog. UUID player lookup now uses one Redis GET rather than EXISTS followed by GET, avoiding a round trip and the deletion race between those calls; missing or malformed cached records return null and are logged. The Bukkit instance monitor now also uses a bounded two-worker executor with a 128-task queue, preventing Redis scans from accumulating without limit during slowdowns. Redis deletion and cached-player existence checks now safely handle disabled, absent, or closed Redis connections. Player deserialization tolerates older records that omit integration data or optional skin/join-time fields while still rejecting records missing required identity fields.
- Cached player discovery now reads values in bounded batches of 256 using Redis `MGET`, replacing the previous one-GET-per-player pattern while retaining cursor-based key discovery.
- Player join lookups now carry a per-session token. Disconnect invalidates the token, and a delayed Redis result cannot install an old player object after the same UUID reconnects.
- Pending Paper join attempts now use the shared `PendingPlayerJoins` tracker. Its unit tests cover reconnect supersession, quit invalidation, stale completion rejection, and independent players; the listener uses the same tested tracker for async lookup completion and delayed session notifications.
- Player integration data is now validated when an integration callback returns, rather than failing later during asynchronous player serialization. Blank callback results normalize to an empty JSON object; null or malformed JSON fails immediately with the integration ID in the exception. Single-integration updates now perform one registry lookup instead of a contains-then-get sequence.
- Persistence ordering is coordinated per UUID across all `JadedSyncPlayer` objects in a single Paper process, and every write now also carries the immutable proxy-issued backend-session token captured by that player object. Redis Lua compares the token and writes the player record atomically; stale backend writes are rejected across processes.
- Velocity session installation and disconnect cleanup are serialized on its bounded Redis task executor. Disconnect cleanup uses an atomic compare-and-delete script against the active token before deleting `jadedsync:players:<uuid>`, preventing an old disconnect from deleting a newer session's data.
- Proxy connection ownership now uses the shared, unit-tested `PlayerSessionRegistry` in production. It accepts disconnect cleanup only from the exact connection object that registered the current token; tests cover stale reconnect disconnects, same-connection token rotation, and independent players.
- Paper shutdown now stops scheduled instance monitoring first, gracefully drains its scan executor, then drains the shared API/persistence executor while Redis remains open, and only then unregisters the backend and closes Redis. Both executor drains have bounded waits and interrupt-aware forced shutdown fallbacks.
- `JadedSyncPlayerMap` now enforces a one-to-one UUID/name index: replacing a UUID removes its previous name, and a normalized-name collision evicts the stale UUID entry. Focused tests cover case-insensitive lookup, UUID replacement, duplicate-name eviction, and stale-object removal.
- Player persistence uses a plugin-wide coordinator keyed by UUID, so detached `JadedSyncPlayer` objects in the same Paper process share one revision sequence. Stale queued snapshots are discarded, rejected submissions do not invalidate an earlier accepted snapshot, and per-player Redis writes are serialized without holding the revision lock during network I/O. The Redis-side token comparison supplies cross-backend fencing; coordinator state is removed when pending writes finish.
- `PlayerPersistenceCoordinator` now has an injectable writer/executor seam, with Paper-module unit tests for stale queued snapshots, executor rejection rollback, independent UUIDs, and recovery after a failed Redis write. These tests exercise the ordering logic without requiring a live Paper server or Redis instance.

### Distributed player-session fencing

The first end-to-end session-fencing implementation is now on `modernization`.

- Velocity issues a fresh opaque UUID token for every successful backend connection, including transfers, and associates it with the exact proxy `Player` object.
- Session installation is an atomic Redis Lua operation: it sets both `jadedsync:sessions:<uuid>` and `jadedsync:session-backends:<uuid>` before publishing the versioned `player.session` notification.
- Velocity serializes session installation and disconnect cleanup through one bounded executor. Shutdown now waits for the subscriber to stop and for accepted queue work to drain before closing the Jedis pool; waits are bounded, interruption is preserved, and forced shutdown is logged. Queued asynchronous key deletions execute directly against the still-open pool, rather than re-entering a synchronous method that rejects work after shutdown begins. A stale disconnect event cannot remove the token for a replacement proxy player object.
- Paper reads the authoritative token and backend keys during its asynchronous join load. If the proxy install has not completed when `PlayerJoinEvent` fires, the join remains pending and the matching `player.session` notification resumes it. Pub/Sub is treated as a notification rather than authority; Paper validates notifications against its configured backend name.
- Each queued player write captures the token current at submission time. A validated notification for the same backend can rotate the token on the active player object; already queued writes retain the old token and are rejected by Redis after the transition.
- Paper writes use a Redis Lua compare-and-set: the player record is updated only if the active session key still equals the captured token.
- Velocity disconnect cleanup compares the same token and atomically removes both the session key and active player cache only when it is still current.

The player Redis key remains an active-session cache, not durable offline storage. Session tokens currently have no TTL; lease expiry and renewal need a separate policy before expiry is introduced. Redis Pub/Sub can be missed during subscriber outages, so join-time token reads are the recovery path. The shared `SessionScripts` class now owns the exact Lua scripts used by both production platform modules. Testcontainers-backed JUnit tests execute those scripts against Redis 7.4 and cover atomic token/backend installation plus Pub/Sub notification, active-token-only player writes, and compare-and-delete cleanup that cannot remove a newer session. Live Paper/Velocity lifecycle tests are still needed for backend transfers and coordinated shutdown races; proxy reconnect ownership now has shared production code and focused unit coverage.

- Broader player/server model tests and a formal external protocol schema remain outstanding. The Redis Lua integration tests run as part of the Maven verification lifecycle and require Docker on the CI runner.

This remains a partial modernization, not a release-ready build. Revalidate every change against the full source tree and both platform APIs before merging.
