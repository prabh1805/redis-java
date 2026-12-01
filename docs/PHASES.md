# PHASES.md

Build order. Each phase ends in a server that runs and does something visible.

**Status: phases 1–7 done. Phase 8 in progress — see [WORKLOG.md](WORKLOG.md).**
Update the checkboxes as phases complete.

---

## Before phase 1 — the groundwork

- [x] Understand what Redis is, why it exists, how it differs from a relational
      database, and where using it is a mistake
- [] Read the RESP2 spec (redis.io/docs/reference/protocol-spec) — short, and
  the whole protocol
- [x] Install real Redis locally. It's the reference implementation and the
      benchmark control; every behavioural question gets answered by trying it
      against the real one first
- [x] Project scaffolding: plain Java 21, Maven or Gradle, **no Spring**

No Spring anywhere in this project. It brings a DI container, an HTTP stack and
an opinionated lifecycle, none of which a Redis server wants. The admin API in
phase 4 uses the JDK's built-in HTTP server. Writing plain Java here is part of
the point.

---

## Phase 1 — RESP and a hash map

**Goal:** `redis-cli` connects and basic commands work.

**Concepts to cover first**

- TCP sockets in Java — `ServerSocket`, accept loops, what a connection is
- Blocking I/O, and what blocks where
- Virtual threads — what they are, why one per connection is viable now
- RESP2 — why a binary-ish protocol beats JSON here, how length prefixes avoid
  parsing ambiguity

**Build**

- [x] Accept loop, one virtual thread per connection
- [x] RESP parser — reads arrays of bulk strings, which is all a client sends.
      Other types aren't parsed (only needed later, e.g. reading replies as a replica)
- [x] RESP serializer — simple string, error, integer, bulk string, null.
      Array writer added in phase 2 (RJ-21)
- [x] Command dispatch
- [x] `PING`, `ECHO`, `SET`, `GET`, `DEL`, `EXISTS`
- [x] Keyspace — `ConcurrentHashMap<Key, byte[]>`. Values become a `Value`
      type in phase 2

**Loose ends** (found in review after the build list was done — not part of the
original plan)

- [x] A value containing byte `0xFF` drops the connection: `ByteReader.read()`
      returns the signed byte, so `0xFF` comes back as `-1` and looks like
      end-of-stream. Breaks binary safety
- [x] An empty command (`*0`) throws `IndexOutOfBoundsException` and kills the
      client's thread without a reply
- [x] `DEL` / `EXISTS` take one key only; real Redis accepts many and returns a count
- [x] Client disconnect logs a `Protocol error: expected '*'` stack trace —
      treat end-of-stream as a clean close
- [x] Parser doesn't reject malformed input (non-digit lengths, negative counts)
- [x] `Key` keeps the caller's array instead of copying it — kept that way on
      purpose (2026-12-01): copying on every lookup doubles allocation on the hot
      path, and the parser gives each command arrays nobody else holds. The
      ownership rule is written down in `Key`
- [x] Remove the per-command debug `println` in `Server`
- [x] No tests yet

Verified 2026-12-01 (code, tests, and live against real Redis 8.10.3): fixed in
`005c791` (0xFF), `6a979af` (`*0`), `4e1b7ce` / RJ-16 (multi-key DEL/EXISTS),
`f79528a` + `28a9963` (clean disconnects, no stack trace in the log), RJ-17
`1ce4374` / `d106b5d` (parser validation), `c45f345` (debug output), RJ-20
`28a9963` (tests).

**Decide early:** keys as `byte[]`, not `String`. Redis keys are binary-safe and
retrofitting this later means touching everything. A wrapper class with proper
`equals`/`hashCode` is needed since arrays don't hash by content.

**Done when:** `redis-cli -p 6379` connects, `SET foo bar` returns `OK`,
`GET foo` returns `bar`, and `redis-cli` doesn't complain about malformed
replies.

✅ Verified 2026-10-29 with `redis-cli` 8.10.1: all six commands, arity errors
and unknown-command error reply correctly.

---

## Phase 2 — Data types

**Goal:** all five Redis types, driven from `redis-cli`.

**Concepts to cover first**

- Why Redis is a "data structure server" rather than a key-value store
- Skip lists — structure, probabilistic balancing, why not a red-black tree
- The two-structure problem for sorted sets: ordering by score _and_ O(1)
  lookup by member

**Build** (progress and evidence per ticket in [WORKLOG.md](WORKLOG.md))

- [x] Dispatcher: one class per command behind a `Command` interface and a
      registry; Redis's signed arity checked in one place (RJ-31, RJ-32)
- [x] Dispatcher tests; unknown-command error byte-identical to real Redis (RJ-33)
- [x] `Value` type per key, RESP array writer, one central wrong-type check (RJ-21)
- [x] Lists: `LPUSH` `RPUSH` `LPOP` `RPOP` `LRANGE` `LLEN` (RJ-22) — plus a
      keyspace lock, after a benchmark showed concurrent pushes being lost
- [x] Hashes: `HSET` `HGET` `HGETALL` `HDEL` (RJ-23)
- [x] Sets: `SADD` `SREM` `SMEMBERS` `SISMEMBER` (RJ-24)
- [x] Sorted sets: `ZADD` `ZSCORE` `ZRANGE` `ZRANGEBYSCORE` `ZREM` — skip list plus
      hash map (RJ-25). Hand-written skip list with spans for O(log n) rank
- [x] `TYPE`, and a wrong-type error for every command (RJ-26)
- [x] Phase 2 test suite gaps closed (RJ-30)

**Done when:** every type works from `redis-cli`, `ZRANGEBYSCORE` returns
correct ranges, and `LPUSH` on a string key returns a `WRONGTYPE` error.

✅ Verified 2026-12-01 against real Redis 8.10.3: 219 `redis-cli` commands
identical, 451 raw-socket commands byte-identical apart from two documented
cases, 374 JUnit tests green. Details in [WORKLOG.md](WORKLOG.md).

---

## Phase 3 — Expiry

**Goal:** keys expire without a background scan eating the CPU.

**Concepts to cover first**

- Why scanning every key doesn't scale
- Lazy deletion — cheap, but expired keys hold memory indefinitely
- Active sampling — Redis's adaptive probabilistic sweep, and why the
  25%-retry loop is the clever part

**Build** (tickets RJ-34..36, evidence in [WORKLOG.md](WORKLOG.md))

- [x] `EXPIRE` `TTL` `PERSIST` `SETEX` (RJ-34)
- [x] Separate expiry table: key → expiry timestamp (RJ-34)
- [x] Lazy deletion — an expired key is deleted the moment anything touches it.
      Pulled forward into RJ-34: expired keys have to be invisible from day one
- [x] Naive full scan **first**, deliberately (RJ-35)
- [x] Measure it with a million keys, watch it fall over (RJ-35) — numbers in WORKLOG
- [x] Replace the scan with active sampling at 10Hz; before/after numbers (RJ-36)

**Done when:** a million keys with TTLs are collected steadily, with no CPU
spike and no unbounded memory growth. The before/after numbers from the naive
version are worth keeping.

✅ 2026-12-01: with 1M–4M keys carrying TTLs, idle CPU 0% (naive: 17–33%) and
worst client stall 3–4 ms (naive: 26–84 ms); under continuous churn the
key count stays flat. Open: reclaim is ~2× slower than real Redis, and one
unexplained 90 s stall in 12 runs — see [WORKLOG.md](WORKLOG.md).

---

## Phase 4 — The dashboard

**Goal:** see what the server is doing.

**Concepts to cover first**

- Why `KEYS *` is dangerous and `SCAN` exists — cursor-based iteration
- The constraint the admin API creates: it must not block command execution
- Server-sent events vs polling

**Build** (tickets RJ-38..40)

- [x] JDK `HttpServer` on port 8080 (RJ-38)
- [x] Atomic counters for stats, updated during command execution — no keyspace
      access needed (RJ-38)
- [x] Cursor-based key scan that yields between batches (RJ-39) — plus `SCAN` and `KEYS`
- [x] `GET /api/stats` (RJ-38); [x] `/api/keys`, `/api/key` (RJ-39); [x] `/api/stream` (RJ-40)
- [x] Dashboard: plain HTML and JavaScript, no framework. Live ops/sec chart, key
      browser, value inspector (RJ-40)

**Done when:** you can watch active expiry collecting keys in waves, live, in a
browser.

✅ 2026-12-01: three expiry waves show up in the stream the page plots (see
RJ-40 in WORKLOG.md). The by-eye browser check is the user's — Claude can't open
a browser from the session.

---

## Phase 5 — Persistence

**Goal:** survive a restart. Survive `kill -9` with a known, bounded loss.

**Concepts to cover first**

- Write-ahead logging and why appending is fast
- `fsync`, the page cache, and what durability actually guarantees
- The durability/throughput tradeoff, which the fsync policies make concrete
- `fork()` and copy-on-write — what Redis does, and why Java can't

**Build** (tickets RJ-41..43)

- [x] AOF: append write commands in RESP format (RJ-41)
- [x] fsync policies: `always`, `everysec`, `no` — all three, benchmarked (RJ-41),
      with group commit
- [x] Replay on startup (RJ-41)
- [x] AOF rewrite: compact to the minimal command set, buffering writes during the
      rewrite (RJ-42)
- [x] Snapshots: stop-the-world first, measure the pause, then decide whether a
      copy-on-write approach is worth building (RJ-43) — decided not yet, see WORKLOG

**Done when:** `kill -9` during sustained writes loses no more than each policy
permits, and there's a table of ops/sec per fsync policy.

✅ 2026-12-01: 0 acknowledged writes lost in 9 `kill -9` runs; ops/sec per
policy measured against real Redis, with group commit taking `always` from 365
to ~9k SET/s. Rewrite and snapshot pauses measured (no fork in Java).

---

## Phase 6 — The concurrency experiment

**Goal:** two concurrency models, measured against each other.

**Concepts to cover first**

- Why real Redis runs commands on one thread, and what that buys — atomicity
  without locks
- `select` / `epoll` / `kqueue`, and what `java.nio.Selector` wraps
- Non-blocking I/O, partial reads, and buffering across reads
- Where lock contention actually costs under the virtual-thread model

**Build** (tickets RJ-44..46)

- [x] Incremental RESP decoder shared by both models — also fixes RJ-29 (RJ-44)
- [x] Single-threaded NIO event loop as an alternative to virtual threads (RJ-45)
- [x] A switch to run either: `--io threads|eventloop` (RJ-45)
- [x] Same `redis-benchmark` against both, at 1 / 10 / 50 / 200 / 1000 connections (RJ-46)

**Done when:** there's a table of ops/sec and p99 for both models at several
connection counts, and an explanation of where the crossover is and why.

✅ 2026-12-01: 120 measurements (WORKLOG, RJ-46). Finding: there is no crossover
on this workload — the event loop matches or beats virtual threads at every
connection count, by 2–3× once requests are pipelined. Why: commands run under
one lock either way, so threads add wakeups and lock hand-offs but no
parallelism. The event loop is now the default.

This is the strongest interview material in the project — an experiment with a
result, not a preference.

---

## Phase 7 — Replication

**Goal:** a replica that stays consistent and recovers from being killed.

**Concepts to cover first**

- Asynchronous replication and the consistency it gives up
- What is lost when a master dies before replicating an acknowledged write
- Replication backlog as a ring buffer, and what happens when it's exhausted

**Build** (tickets RJ-47..49)

- [x] Master side: command stream to replicas, 1 MB backlog, `PSYNC` full and
      partial resync, `ROLE` (RJ-47)
- [x] `REPLICAOF` — replica connects to master (RJ-48)
- [x] Full resync on the replica: load the snapshot, then apply the stream (RJ-48)
- [x] Partial resync via offsets after a broken link (RJ-48)
- [x] Replica serves reads, refuses writes (RJ-48)
- [x] Under load: consistency, kill/restart recovery, lag (RJ-49)

**Done when:** a replica stays consistent with a master under sustained writes,
and recovers correctly after being killed and restarted.

✅ 2026-12-01: after 10 s of writes from 150 clients, and after `kill -9` +
restart of the replica mid-load, 0 of ~50,000 keys differ (2 runs each); lag
median 41–46 KB at 6–8 MB/s of stream; full resync of 1M keys ≈ 1.1 s.

---

## Phase 8 — Measure and write it up

**Goal:** numbers, next to real Redis.

**Build** (tickets RJ-50..52)

- [x] `redis-benchmark` runs against both your server and real Redis — `bench/bench.py` (RJ-50)
- [x] Record: ops/sec (GET and SET), p50/p99/p99.9, memory per key (RJ-50); ops/sec
      per fsync policy (RJ-41), per concurrency model (RJ-46), snapshot pause
      (RJ-43), replica lag (RJ-49)
- [x] Profile where the gap against real Redis comes from — expect GC, object
      headers, lack of zero-copy (RJ-51) — and fix what the profile found
- [ ] README with the design decisions, the results, and reproduction steps (RJ-52)

**Done when:** someone else can clone the repo and reproduce the results table.

---

## Stopping points

Every phase leaves a working server. If interest or time runs out:

- **After phase 2** — a working in-memory Redis with all five types. Thin but real.
- **After phase 4** — the above plus expiry and a dashboard. A complete small project.
- **After phase 6** — the strongest stopping point. Persistence and a measured
  concurrency experiment is a genuinely good portfolio piece.
- **After phase 8** — the full thing.

Phases 1–6 are the project. Phases 7–8 are the extension.
