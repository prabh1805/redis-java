# Work log

What was built, why, and how it was checked — one entry per ticket, newest last.
The **Resume material** section at the top is kept current as tickets land: each
line is a claim backed by an entry below, so it can be lifted into a CV without
re-deriving the numbers.

Verification method used throughout: every behaviour is compared against real
Redis (8.x, same machine, port 6380). `redis-cli` sessions are replayed against
both servers and diffed; anything `redis-cli` hides (reply types, exact error
bytes) is compared on a raw socket, byte for byte.

---

## Resume material

- Built a Redis-compatible server in plain Java 21 (no frameworks, JUnit only)
  that real `redis-cli` drives directly over the RESP2 wire protocol.
- Designed an extensible command layer — one class per command behind a
  `Command` interface and a startup registry — with Redis's signed arity
  convention enforced in a single place; replaced a growing `switch` dispatcher.
- Matched real Redis's replies byte for byte, including its unknown-command
  error (128-byte quoting budget, CR/LF sanitising, C-string NUL truncation),
  verified by differential testing against a live Redis instance.
- Found and fixed a locale bug: a JVM with a Turkish default locale lowercases
  `PING` to `pıng` (dotless ı) and rejects valid commands; fixed with
  `Locale.ROOT` and pinned with a regression test.
- Centralised Redis's type check: one `Keyspace.get(key, type)` throws, the
  dispatcher writes WRONGTYPE — placed *inside* command execution after
  confirming against real Redis that argument errors take precedence over type
  errors.
- Found a data race with `redis-benchmark` (50 clients × 100k LPUSH to one key
  lost 2–4% of writes under thread-per-connection); fixed with a keyspace-wide
  lock that gives every command Redis's atomicity, held only while the reply is
  built in memory — 0 lost writes and ~143k LPUSH/s afterwards. Two regression
  tests (pushes alone; pops racing pushes) fail every run with the lock removed.
- Implemented Redis lists (LPUSH/RPUSH/LPOP/RPOP with count/LRANGE/LLEN) with
  replies byte-identical to Redis 8.10 across 45+ edge cases (negative and
  out-of-range indices, start > stop, 64-bit overflow, strict integer parsing).
- Implemented Redis hashes with binary-safe field names, matching Redis's
  observable insertion-order HGETALL output by choosing `LinkedHashMap` over
  `HashMap` after inspecting Redis's listpack encoding behaviour.
- Reproduced Redis's set-encoding behaviour (sorted *intset* for all-integer
  sets, insertion-ordered *listpack* after the first non-integer, with the
  conversion preserving sorted order) so `SMEMBERS` output matches Redis 8
  exactly for small sets — about 15 lines on top of a `LinkedHashSet`.
- Hand-wrote a span-augmented skip list (Redis's `zskiplist` design) for sorted
  sets: O(log n) insert/delete/rank, so `ZRANGE` at rank 999,990 of a 1M-member
  set runs as fast as at rank 0, and `LIMIT 400000 10` skips by rank instead of
  walking. Verified with a 20,000-operation randomized differential test against
  a reference model, which catches deliberately injected span bugs.
- Ported C `strtod` acceptance rules and Redis's `d2string`/fpconv score
  formatting to Java: 347-command differential run against Redis byte-identical
  apart from two documented cases; score text identical for 99.85% of 10,000
  random doubles (every difference round-trips to the same double).
- Type safety across all 20 type-specific commands with the WRONGTYPE check written once;
  an 80-combination matrix test (every type-specific command × every other
  type) plus a byte-level diff of all 80 against Redis.
- Key expiry (EXPIRE/TTL/PERSIST/SETEX) matching Redis 8 byte for byte across
  105 commands run against a live Redis with real time passing — including
  64-bit overflow boundaries and Redis's nearest-second TTL rounding. Time is
  injected into the keyspace, so tests run on a controllable clock with no sleeps.
- Built the deliberately naive expiry collector first and measured it falling
  over: scanning 1M → 4M TTL keys at 10Hz under the keyspace lock grew sweeps
  from 18 → 58 ms, idle CPU from 17% → 34% of a core and worst client stall
  from 21 → 106 ms — while expiring nothing — against a 0% / 1.5 ms baseline.
- Replaced it with Redis's adaptive active-expiry sampling (20 random keys,
  repeat while >25% expired, 25 ms budget) over an O(1)-random-pick expiry
  table: at 1M–4M TTL keys idle CPU fell from 17–33% to 0% and worst client
  stall from 26–84 ms to 3–4 ms, with GET throughput back at baseline.
  Benchmarked side by side against the naive build and real Redis, including
  where ours still trails Redis and why (per-key cost; Redis's fast expire
  cycles).
- Added Redis's inline protocol (a port of `sdssplitargs`: quoting, `\xHH`
  escapes, unbalanced-quote and 64 KB limits) and aligned protocol-error replies
  with Redis, which made `redis-cli --pipe` bulk loads exit cleanly; 27 of 29
  malformed-input cases byte-identical to Redis, the other two deliberate.
- Implemented Redis's SCAN guarantee (every key present for the whole scan is
  returned at least once) with a slot-array keyspace walked top-down, so
  swap-removals can only cause duplicates, never misses — verified by a
  300-trial property test that mutates the keyspace between every batch.
  Measured on 1M keys: `KEYS *` stalls other clients 663 ms, a full `SCAN`
  iteration at most 8 ms.
- Built a live dashboard with no framework: server-sent events from the JDK
  `HttpServer` (each open page parks a virtual thread on a lock condition),
  hand-drawn SVG charts with hover tooltips, a SCAN-based key browser and a
  binary-safe value inspector.
- Built an append-only file with Redis's three fsync policies and found, by
  benchmarking against Redis, that per-command fsync under the lock gave 365
  SET/s with `always` vs Redis's 7,168; implemented group commit (one write +
  fsync per batch, outside the lock) → 8,600–9,100 SET/s, and `no`/`everysec`
  up from 72–80k to 102–114k. 0 acknowledged writes lost across 9 `kill -9`
  runs under load; relative TTLs logged as absolute times so replays are exact.
- AOF rewrite without `fork()`: freeze the dataset under the lock, write the
  file in the background, buffer writes made meanwhile and swap atomically —
  measured the price of no fork at 1M keys: a 241–250 ms pause vs Redis's 2 ms.
- Designed a checksummed binary snapshot format (exact doubles, binary-safe,
  atomic temp-file-and-rename writes) with SAVE/BGSAVE and startup loading;
  1M keys → 32 MB, loaded in 222 ms.
- Rewrote the protocol parser as an incremental push decoder shared by the
  blocking and non-blocking servers; fixed a memory-exhaustion bug (a 16 MB bulk
  header reserved 16 MB before any data arrived): 300 such clients now hold
  20 MB of heap instead of 4.8 GB.
- Built a single-threaded NIO event loop (Redis's model) beside the
  virtual-thread model, sharing every command, the AOF and the admin API: group
  commit falls out of the loop (one fsync per pass), replies are written
  non-blocking after the command — which cut the `KEYS *` stall on 1M keys from
  663 ms to 127 ms.
- Ran the concurrency experiment (120 measurements: 3 servers × 5 connection
  counts × GET/SET × pipelining, twice): the event loop matched or beat virtual
  threads everywhere — 1.0–1.6M pipelined ops/s vs 0.4–0.6M, p99 at 1,000
  connections 28 ms vs 55–124 ms — and explained why (a single lock gives
  threads overhead without parallelism). Found and fixed a hang at 1,000
  connections caused by Java's default accept backlog of 50.
- Built master→replica replication with full and partial resync (replication
  ID + byte offsets + a 1 MB ring-buffer backlog, Redis's PSYNC shape), slow
  replicas isolated on their own feeder threads, and tested link failure with an
  in-test TCP proxy that cuts connections.
- Verified replication under load with two real servers: 0 of ~50,000 keys
  differ after 10 s of writes from 150 clients and after `kill -9` of the
  replica mid-load; median lag ~45 KB at 6–8 MB/s; 1M-key full resync ≈ 1.1 s.
  The load test caught an event-loop crash (concurrent modification during a
  replica hand-over), fixed with a regression test.
- Wrote a one-command reproducible benchmark (`bench/bench.py`) against real
  Redis: GET/SET throughput within ±13% of Redis 8.10 at 50 connections; memory
  per key 2.5× Redis for strings and 4–13× for small collections, explained by
  Redis's packed encodings vs JVM objects.
- Profiled with Java Flight Recorder and fixed what it found: 15% of CPU was
  encoding a replication stream with no replicas (now started lazily, like
  Redis) and ~12% was building RESP headers through Strings (now written as
  bytes) → +5–32% throughput and p99.9 down from ~4 ms to 0.8–1.8 ms; switched
  active expiry to Redis's 10% rule, halving uncollected garbage under churn.
- Test suite: 556 JUnit 5 tests, all green (as of RJ-52).

---

## Phase 2 — data types

### RJ-31 / RJ-32 — command interface, registry, delete the switch

*2026-12-01 · commit `07debbb`*

**Before:** `CommandHandler` routed and executed every command in one `switch`,
with a separate min/max arity helper per branch. Each new command meant editing
the switch, and phase 2 adds ~25.

**After:**
- `Command` interface: `name()`, `arity()`, `execute(args, keyspace, writer)`.
  One class per command, grouped by the type it works on —
  `command/connection/` (PING, ECHO), `command/generic/` (DEL, EXISTS),
  `command/string/` (GET, SET).
- `CommandRegistry`: `Map<String, Command>` built once in `Server.main`; a
  duplicate name fails at startup rather than silently shadowing.
- `CommandHandler` does five things only: decode the name, look it up, check
  arity, execute, flush.
- Arity follows Redis's signed convention (positive = exactly N, negative = at
  least N, name included), with values taken from `COMMAND INFO` on real Redis:
  ping -1, echo 2, del -2, exists -2, get 2, set -3. The check is one line.
- Edge case: PING declares -1 like Redis but Redis still rejects two or more
  arguments, so `PingCommand` enforces that itself.

**Bug fixed:** `toLowerCase()` used the JVM default locale. Under `tr-TR`,
`"PING".toLowerCase()` is `"pıng"`, which matches nothing. Now `Locale.ROOT`.

**Checked:** 100 tests green; `redis-cli` session for all six commands and their
arity errors diffed identical against real Redis.

### RJ-33 — dispatcher tests; real unknown-command error

*2026-12-01*

**Tests added** (`CommandHandlerTest`, `CommandRegistryTest`):
- Dispatch is tested with a recording stub command, separate from the real
  commands: exact arity accepted, one below and one above rejected, negative
  arity accepts the minimum and more — and in every rejected case the command is
  shown **not** to have executed.
- A parameterised table runs every registered command one argument below and
  above its arity.
- The arity error names the command in lowercase whatever case the client sent.
- Registry: lookup, unknown name → null, duplicate name → exception.
- The phase-1 behaviour of each command still holds end to end.

**Behaviour fixed:** unknown commands replied `ERR unknown command`. Real Redis
replies `ERR unknown command 'NoSuch', with args beginning with: 'a' 'b' `.
Probing real Redis on a raw socket showed the exact rules, now reproduced:

| Rule | Example |
|---|---|
| Name quoted as sent (not lowercased), cut to 128 bytes | `'NoSuch'` |
| No `, with args…` suffix when there are no arguments | `ERR unknown command 'x'` |
| Args appended while < 128 bytes written, each cut to the room left | 100 a's then 25 b's |
| CR and LF become spaces (keeps the error on one line) | `'no  such'` |
| A NUL byte ends an argument (C `%.*s` semantics) | `\xff\x00z` → `'\xff'` |

Since the message quotes client bytes, it is built as `byte[]` and written via a
new `RespWriter.writeError(byte[])` — never round-tripped through `String`.

**Checked:** 113 tests green; `redis-cli` session diffed identical; 11 raw-socket
cases (long names, the 128-byte budget boundaries at 127/128, CR/LF, `0xFF`/NUL,
empty name) byte-identical to real Redis.

### RJ-21 — RESP arrays and where the type check lives

*2026-12-01*

The `Value` interface (each value carries its `Type`) and `StringValue`/`ListValue`
landed with RJ-32. This ticket finished the groundwork:

**`RespWriter.writeArray(List<byte[]>)`** and **`writeNullArray()`**. Real Redis
answers both ways depending on the command, so both are needed:

| Command on a missing key | Real Redis |
|---|---|
| `LRANGE` / `HGETALL` / `SMEMBERS` / `ZRANGE` | `*0` (empty array) |
| `LPOP key` | `$-1` (null bulk) |
| `LPOP key 2` | `*-1` (null array) |

**Where the WRONGTYPE check lives — decided by probing real Redis first.** The
obvious place is the dispatcher: look up `args[1]`, compare types, reject before
executing. Real Redis shows that is wrong — it parses arguments *before* checking
the key's type:

```
SET s x
LRANGE s a b        → ERR value is not an integer or out of range   (not WRONGTYPE)
ZADD s nan? m       → ERR value is not a valid float                 (not WRONGTYPE)
LPOP s x            → ERR value is out of range, must be positive    (not WRONGTYPE)
```

So the check has to run inside the command, after parsing, while still not
being repeated in every class:

- `Keyspace.get(key, Type)` returns the value or null, and throws
  `WrongTypeException` if the key holds another type. The comparison uses the
  type tag every `Value` carries.
- `CommandHandler` catches it and writes the exact Redis text — the only place
  that string exists.
- Commands bind the typed value with pattern matching, which also treats a
  missing key as "not there":
  `if (keyspace.get(key, Type.LIST) instanceof ListValue list) { ... }`
- Rule for commands: do every lookup before writing any reply bytes, so a
  WRONGTYPE never follows a half-written reply.

`GET` moved onto it (it had its own copy of the WRONGTYPE string).

**Checked:** 126 tests green (array encoding incl. binary and empty items, the
typed lookup, the handler turning the exception into the error); regression
`redis-cli` replay of all existing commands identical to real Redis.

### RJ-22 — lists, and the race that came with them

*2026-12-01*

**Commands** (`command/list/`): `LPUSH` `RPUSH` (-3), `LPOP` `RPOP` (-2, with
Redis's optional count), `LRANGE` (4), `LLEN` (2). Operations live on
`ListValue` — `pushLeft/Right`, `popLeft/Right`, `range`, `size` — so no command
knows there's a `LinkedList` inside. `range` uses `listIterator(start)`, which
walks in from whichever end is nearer.

**Redis behaviour pinned by probing it first:**

| Case | Real Redis |
|---|---|
| `LPOP missing` / `LPOP missing 2` / `LPOP missing 0` | `$-1` / `*-1` / `*-1` |
| `RPOP l 0` on an existing list | `*0`, list untouched |
| `LPOP l 100` on a 3-element list | all 3, key deleted |
| `LPOP l -1`, `LPOP l x` | `ERR value is out of range, must be positive` |
| `LPOP l 1 2` | arity error, even though arity is -2 |
| `LRANGE l 3 1`, `-1 -3`, `7 10`, `1 -100` | `*0` |
| `LRANGE l -100 100` | whole list (clamped) |
| `LRANGE l LONG_MAX LONG_MIN` | `*0`, no overflow |
| `LRANGE l 01 2`, `+2`, `" 1"`, `-0`, `1e2` | `ERR value is not an integer or out of range` |
| List emptied by any pop | key deleted (`EXISTS` → 0) |

Integer arguments go through `Arguments.parseLong`, a port of Redis's
`string2ll` rules: `0`, or optional `-` then 1–9 then digits, within 64 bits.
Accumulates negatively so `Long.MIN_VALUE` parses without overflow.

**The race.** Strings never needed a lock: a `ConcurrentHashMap` put or get is
atomic on its own. Lists are read-modify-write — look up the list, create it if
missing, push — and the server runs one virtual thread per connection.
Measured before fixing:

```
redis-benchmark -t lpush -n 100000 -c 50   (all to one key, "mylist")
LLEN mylist → 95,635 / 96,705 / 98,049      expected 100,000  (2–4% lost)
```

Two failure modes: `LinkedList` isn't thread-safe, and two clients can both see
the key missing, both create a list, and one overwrites the other. Per-key
`computeIfAbsent` would fix the second but not compound operations like "pop,
then delete the key if empty".

**Fix:** one `ReentrantLock` on the keyspace, held by `CommandHandler` around
`execute` — every command runs alone, which is exactly Redis's guarantee from
its single thread. Details that mattered:
- `ReentrantLock`, not `synchronized` — on a Java 21 runtime `synchronized`
  pins the virtual thread to its carrier.
- The socket stream is now a `BufferedOutputStream`, so a reply built under the
  lock is only bytes in memory; the socket write happens at `flush()`, after
  unlocking. A slow client can't hold the lock.
- Arity and unknown-command errors are written without taking the lock.

After: `LLEN` = 100,000 on every run. `KeyspaceLockTest` (32 virtual threads ×
2,000 LPUSH) fails with the lock removed — checked — and passes with it.

This is the "build B, then A" plan from DESIGN.md showing up early: thread per
connection needs a lock to get the atomicity Redis gets for free. Phase 6
measures what that lock costs against a single-threaded event loop.

**Throughput snapshot** (`redis-benchmark -n 100000 -c 50 -q`, one run each,
same laptop, real Redis 8.10.3):

| | ours | real Redis |
|---|---|---|
| SET | 118k/s | 165k/s |
| GET | 125k/s | 137k/s |
| LPUSH | 142k/s | 115k/s |
| LPOP | 151k/s | 145k/s |
| LRANGE_100 | 75k/s | 73k/s |

Single runs on a laptop — real Redis's own LPUSH moved between 115k and 169k
across runs — so read this as "same order of magnitude", not a ranking.
Proper numbers (repeated runs, p99, connection sweeps) are phase 6.

**Checked:** 186 tests green (`ListValueTest` checks `range` directly against
14 index cases from real Redis; `ListCommandsTest` covers every command, the
empty-list cleanup, binary elements and WRONGTYPE on all six); a 46-command
`redis-cli` session diffed identical to real Redis; 11 raw-socket cases
(binary and empty elements, null vs empty arrays, 64-bit bounds)
byte-identical.

### RJ-23 — hashes

*2026-12-01*

**Commands** (`command/hash/`): `HSET` (-4, many pairs), `HGET` (3), `HGETALL`
(2), `HDEL` (-3). New `HashValue` with `put` (says whether the field was new),
`get`, `remove`, `isEmpty`, `fieldsAndValues`.

**Field names are binary-safe** — stored through the same `Key` wrapper used
for keys (content-based `equals`/`hashCode`), which gained a `bytes()` accessor
so HGETALL can write them back out. `\xff` and `\xff\x00` are different fields.

**Ordering — a choice made by looking at Redis, not assuming.** Redis doesn't
promise any HGETALL order, but small hashes use the *listpack* encoding, which
returns fields in insertion order, and an update leaves a field where it was:

```
HSET h f1 v1 f2 v2 ; HSET h f1 new f3 v3 ; HGETALL h   →  f1 new f2 v2 f3 v3
```

A `HashMap` would give a different order and fail a side-by-side diff for no
good reason; `LinkedHashMap` behaves exactly like listpack here (insertion
order, and `put` on an existing key keeps its position). Same O(1) operations.

**Redis details pinned:**

| Case | Real Redis |
|---|---|
| `HSET h f1 a f2` (dangling field) | arity error, even though arity is -4 |
| `HSET s f v g` on a *string* key | arity error, not WRONGTYPE (args first) |
| `HSET h f a f b` | `1`, value `b` |
| `HSET` updating existing fields | counts only new fields |
| `HDEL h f2 nope f2` | `1` |
| `HGETALL missing` / `HGET missing f` / `HDEL missing f` | `*0` / `$-1` / `0` |
| Last field removed | key deleted |

**Checked:** 203 tests green; 31-command `redis-cli` session identical to real
Redis; 8 raw-socket cases with `0xFF`, NUL and empty field names/values
byte-identical.

### RJ-24 — sets

*2026-12-01*

**Commands** (`command/set/`): `SADD` (-3), `SREM` (-3), `SMEMBERS` (2),
`SISMEMBER` (3). New `SetValue` — `add`/`remove` say whether anything changed
(that's where SADD/SREM counts come from), `contains`, `members`, `isEmpty`.
Members go through `Key`, so they're binary-safe. Last member removed → key
deleted.

**SMEMBERS order — what real Redis actually does.** Redis promises no order,
but its output is deterministic for small sets, and it depends on the encoding:

| Set | Encoding | SMEMBERS order |
|---|---|---|
| `SADD s c a b` | listpack | `c a b` — insertion |
| `SADD n 30 10 20 -5` | intset | `-5 10 20 30` — numeric |
| …then `SADD n x` | listpack (converted) | `-5 10 20 30 x` — sorted order kept, then appended |
| `SADD m b a 3 1` then `2` | listpack | `b a 3 1 2` |
| `SADD z 5 01 -0 3` | listpack | `01` and `-0` are not canonical integers |
| > 512 integers or > 128 strings | hashtable | effectively random |

`SetValue` keeps a `LinkedHashSet` plus one flag, "all integers so far". While
it's set, `members()` sorts numerically; when the first non-integer arrives (or
the set passes 512, Redis's `set-max-intset-entries`), the set is re-laid in
sorted order once and the flag drops — exactly the intset → listpack
conversion. "Integer" uses the same `string2ll` rules as argument parsing,
which moved from `command/Arguments` to `util/Numbers` so `store` doesn't
depend on `command`.

Limit, stated plainly: past Redis's thresholds its order comes from hashtable
iteration, which isn't worth imitating. Ours stays insertion-ordered there.

**Testing-harness bug found on the way:** the side-by-side replay reset both
servers with `FLUSHALL`, which ours doesn't implement — so ours silently kept
state between replays. Every earlier replay had run right after a server
restart, so their diffs stand; the script now restarts our server itself.

**Checked:** 224 tests green (`SetValueTest` pins each ordering case above,
plus the 512 cut-over and 64-bit bounds); 48-command `redis-cli` session
identical to real Redis; 7 raw-socket cases with binary members byte-identical.

### RJ-25 — sorted sets on a hand-written skip list

*2026-12-01*

**Commands** (`command/zset/`): `ZADD` (-4), `ZSCORE` (3), `ZRANGE` (-4, with
`WITHSCORES`), `ZRANGEBYSCORE` (-4, with `WITHSCORES` and `LIMIT`), `ZREM` (-3).

**Structure** — two structures kept in step inside `ZSetValue`:

- `HashMap<Key, Double>` member → score, for O(1) `ZSCORE` and for finding a
  member's current score before moving or removing it.
- `SkipList` (written from scratch, no `TreeMap` / `ConcurrentSkipListMap`)
  ordered by (score, member), members compared as unsigned bytes like `memcmp`.
  Same shape as Redis's `zskiplist`: up to 32 levels, p = 0.25, and a **span** on
  every forward pointer — how many elements that pointer skips. Summing spans
  while descending gives any node's rank, so:
  - `ZRANGE z 500000 500009` finds rank 500,000 in O(log n), not 500,000 hops.
  - `ZRANGEBYSCORE … LIMIT offset count` finds the first in-range node, then
    jumps `offset` places by rank rather than walking them.
- A score update is delete-at-old-score + insert-at-new; `ZREM` removes from
  both; empty → key deleted.

**Measured on 1M members** (`redis-benchmark -n 30000 -c 10`, same laptop):

| Query | ours | real Redis 8.10 |
|---|---|---|
| `ZRANGE big 0 9` | 92k/s | 61k/s |
| `ZRANGE big 500000 500009` | 127k/s | 61k/s |
| `ZRANGE big 999990 999999` | 131k/s | 60k/s |
| `ZRANGEBYSCORE big 5e8 +inf LIMIT 400000 10` | 82k/s | 55k/s |
| `ZSCORE big member:0500000` | 154k/s | 66k/s |

The point is the shape: throughput doesn't fall with rank depth, which is what
O(log n) rank looks like. The ours-vs-Redis column is one noisy laptop run (real
Redis was oddly flat at ~60k here) and isn't a claim of being faster. Both
servers returned identical members and scores at rank 500,000, after the same
pipelined 1M-member load.

**Testing the skip list directly** (`SkipListTest`), since that's where an
off-by-one hides: fixed rank and score-range cases copied from real Redis, tie
ordering on binary members, and a **randomized differential test** — 20,000
random inserts / deletes / score updates over 300 members, checked after every
step against a plain sorted list (lengths, full order, random rank windows,
random score windows with offsets). Mutation-checked: dropping the span
increment in `insert` fails 9 tests; dropping the span decrement in `delete`
fails *only* the randomized test.

**Numbers in and out — matching C, not Java.** Java's `Double.parseDouble` and
`Double.toString` disagree with Redis in many places, so both directions are
hand-written in `util/Numbers`:

| Input | Redis | Java's default |
|---|---|---|
| `0x10`, `0x1p3` (hex floats) | accepted | `0x10` rejected |
| `inf`, `INF`, `Infinity` | accepted | only `Infinity` |
| `1d`, `1f`, `" 1"`, `"1 "` | rejected | accepted |
| `1e400`, `1e-400` | rejected (over/underflow) | `Infinity`, `0.0` |

Range bounds (`ZRANGEBYSCORE` min/max) are parsed more loosely by Redis — plain
`strtod`: leading spaces OK, `""` is 0, `"("` is exclusive 0, a NUL ends the
number, `1e400` is just `inf`. Error text differs too
(`ERR min or max is not a float`). Both parsers are reproduced.

Output follows Redis's `d2string`: whole numbers within ±2^62 print as integers
(`1e17` → `100000000000000000`), everything else as shortest round-trip digits
laid out by a port of fpconv's `emit_digits` (`1e+20`, `2.5e-7`, `0.00001`,
`1.2345678901234e-4`). Java gives the digits — with one fix, since it always
writes two (`4.9E-324` where `5e-324` reads back the same).

Measured agreement on score text: **9,985 / 10,000** random bit-pattern doubles
and **9,998 / 10,000** everyday decimals print identically. Every difference is
Redis's Grisu2 not finding the shortest form (e.g. `7e22` →
`70000000000000004000000`); both strings read back as the identical double.
Porting Grisu2 itself (~300 lines plus a powers-of-ten table) wasn't worth it.

**Error ordering, from probing Redis:** options are parsed before scores and
indices, which are parsed before the type check — e.g. `ZRANGEBYSCORE z x 1 FOO`
is a syntax error, not a float error; `ZADD s x a` on a string key is a float
error, not WRONGTYPE.

**Deliberate differences** (all follow the "reject, never silently ignore"
convention, or are documented quirks):

- `ZADD` flags `NX XX GT LT CH INCR` → `ERR syntax error` (not implemented).
  Consequence: `ZADD s NX 1 a` on a string key says syntax error where Redis
  says WRONGTYPE.
- `ZRANGE` `BYSCORE BYLEX REV LIMIT` → `ERR syntax error`.
- `-0` scores are stored as `0`. Redis prints `0` for small (listpack) zsets but
  `-0` once a zset has switched to its skiplist encoding — copying that would
  mean tracking encoding conversions for a value almost nobody sends.

**Checked:** 361 tests green; **347-command raw-socket differential run
byte-identical to real Redis except the two listed cases** (Grisu2 `7e22`,
`ZADD NX` on a wrong-type key); 41-command `redis-cli` session identical;
1M-member load identical at rank 500,000.

### RJ-26 — TYPE, and WRONGTYPE everywhere

*2026-12-01*

**`TYPE`** (`command/generic/`, arity 2): `+string` `+list` `+hash` `+set`
`+zset`, or `+none`. A simple string, as Redis sends it — the reply is a fixed
type name, not user data. The `Type` enum's names are Redis's, so it's one
`toLowerCase(Locale.ROOT)`.

**WRONGTYPE** needed no new code — the decision in RJ-21 (one typed
`Keyspace.get(key, Type)` that throws, one catch in `CommandHandler`) meant
each type's commands picked it up as they were written. The error text exists
in exactly one source file (`WrongTypeException`).

What this ticket added is proof it holds everywhere:

- `WrongTypeTest` creates a key of each of the five types and runs every
  type-specific command belonging to the other four against it — **80
  combinations** — checking the reply is WRONGTYPE and that `TYPE` still reports
  the original type afterwards (nothing half-applied).
- The type-agnostic commands (`EXISTS`, `DEL`, `SET`, `TYPE`) work on every type;
  `SET` replaces a list/hash/set/zset outright, as in Redis.
- The same 80 combinations plus `TYPE` cases replayed against real Redis on a
  raw socket: **104 / 104 byte-identical.**

**Checked:** 368 tests green; 25-command `redis-cli` session identical.

### RJ-30 — closing the phase-2 test gaps

*2026-12-01*

Went through the ticket's list against what the earlier tickets already pinned:

| Ticket asks for | Where it's covered |
|---|---|
| Happy path per command, per type | `ListCommandsTest`, `HashCommandsTest`, `SetCommandsTest`, `ZsetCommandsTest`, `TypeCommandTest`, `SetCommandTest`, `GetCommandTest` |
| Empty collection removes the key | LPOP/RPOP (single and count), HDEL, SREM, ZREM — one test each |
| WRONGTYPE for the wrong type | `WrongTypeTest` — all 80 combinations, key left unchanged |
| `LRANGE` negative / out-of-range / start > stop | `ListValueTest` (14 cases from real Redis) + `ListCommandsTest` |
| Binary-safe hash fields incl. `0xFF` | `HashValueTest`, `HashCommandsTest` (`0xFF`, `0xFF 0x00`, empty) |
| `SADD` of an existing member → 0 | `SetCommandsTest`, `SetValueTest` |
| Zset ties, incl/excl bounds, score update, map + skip list in sync after `ZREM` | `SkipListTest`, `ZSetValueTest`, `ZsetCommandsTest` |
| `TYPE` on a missing key → `none` | `TypeCommandTest` |
| Skip list ranges tested directly | `SkipListTest` incl. the 20,000-step randomized model check |

**Gaps that were real, now closed:**

- **Pops racing pushes.** `KeyspaceLockTest` only had concurrent pushes. The
  nastier case is a pop emptying the list — deleting the key — while another
  client pushes into the same list object. New test: 16 pushers and 16 poppers
  on one key; every pushed element must end up popped or still in the list.
  With the lock removed it fails every run, and shows a second failure mode the
  push-only test couldn't: `LPOP` reading `null` from a list another client just
  emptied, an NPE that would kill that client's connection.
- **Exceptions on virtual threads were invisible to JUnit.** An uncaught
  exception on a client thread just printed a stack trace; the test could still
  pass. Both lock tests now collect thread errors and fail on them.
- **`SetCommandTest`** in the mirrored package: arity, overwrite, replacing a key
  of another type, binary values, and unsupported options (`NX`, `EX`) being a
  syntax error that stores nothing.

**Correction to earlier entries:** the totals recorded for RJ-24 to RJ-26 were
22 too high. A test class renamed in RJ-24 (`ArgumentsTest` → `NumbersTest`)
left its old report in `target/`, and the count was summed from those reports
without a `clean`. Corrected above (224 / 361 / 368); counts now come from
`mvn clean test`.

**Phase 2 acceptance — final regression run against real Redis 8.10.3:**

| Suite | Commands | Result |
|---|---|---|
| `redis-cli` sessions, RJ-32 → RJ-26 (7 files) | 219 | all identical |
| Raw-socket sorted-set suite | 347 | identical except the 2 documented differences |
| Raw-socket wrong-type matrix + TYPE | 104 | byte-identical |
| Score formatting, random doubles | 20,000 | 99.92% identical; all differences round-trip |

**Checked:** `mvn clean test` — 374 tests, 26 classes, 0 failures.

---

## Phase 2 summary

All five Redis types, 26 commands in total (6 from phase 1, 20 new), every one
verified side by side with real Redis. Known, deliberate differences:

1. Unsupported options are rejected with `ERR syntax error`, never ignored:
   `SET` NX/EX/…, `ZADD` NX/XX/GT/LT/CH/INCR, `ZRANGE` BYSCORE/BYLEX/REV/LIMIT.
2. Scores print as the true shortest form; Redis's Grisu2 occasionally prints a
   longer equivalent (0.15% of random doubles). Same double either way.
3. `-0` scores are stored as `0` (Redis does too for small zsets, not for large).
4. Past Redis's encoding thresholds (sets > 512 integers / 128 members), Redis's
   `SMEMBERS` order is hashtable order; ours stays insertion-ordered.
5. No `FLUSHALL` yet (not in scope) — the test harness restarts the server.

Carried into later phases: the keyspace lock is the thread-per-connection
model's answer to atomicity; phase 6 measures it against a single-threaded
event loop.

---

## Phase 3 — expiry

Phase 3 had an epic but no tickets; three were created with the user's OK:
RJ-34 (commands + lazy deletion), RJ-35 (naive collector, measured), RJ-36
(active sampling, measured). Lazy deletion moved into the first ticket because
expired keys must be invisible from the start — `TTL` -2, `GET` nil — and that
check *is* lazy deletion.

### RJ-34 — expiry table, EXPIRE TTL PERSIST SETEX, lazy deletion

*2026-12-01*

**Store.** `Keyspace` gets a second map, key → deadline (unix ms), holding only
keys that have a TTL — a key without one costs nothing extra. Every accessor
(`get`, typed `get`, `exists`, `delete`, `expiry`, `persist`, and `set`) first
checks the deadline and deletes the key if it has passed. That's lazy deletion:
free when nobody looks, but a key nobody touches again is never freed — the
problem RJ-35/36 exist for.

The clock is a `LongSupplier` passed to `Keyspace` (default
`System::currentTimeMillis`), so tests move time by assignment — exact
boundaries, no sleeps, no flakiness.

**Commands.** `EXPIRE` (-3), `TTL` (2), `PERSIST` (2) in `command/generic/`;
`SETEX` (4) in `command/string/`. `SET` now clears a TTL; adding to a
collection keeps it (`Keyspace.set` leaves TTLs alone and only `SET`/`SETEX`
change them, which is how Redis's `setKey` behaves).

**Redis behaviour, probed first:**

| Case | Real Redis |
|---|---|
| `TTL` no TTL / missing / expired | `-1` / `-2` / `-2` |
| `TTL` rounding | nearest second: `(ms + 500) / 1000` — 9.5s left shows `10` |
| Expired when | `now > deadline` — still there *at* the deadline |
| `EXPIRE k 0`, `EXPIRE k -5` | key deleted, reply `1` |
| `EXPIRE missing 10` / `-5` | `0` |
| `EXPIRE k 9223372036854775` | `ERR invalid expire time in 'expire' command` (×1000 overflows) |
| `EXPIRE k 9223372036854774` | same error (×1000 fits, + now overflows) |
| `EXPIRE k -9223372036854776` | same error (below `LLONG_MIN / 1000`) |
| `EXPIRE k x BOGUS` | `ERR Unsupported option BOGUS` — options parsed before seconds |
| `SETEX s 0 v`, `SETEX s -1 v` | `ERR invalid expire time in 'setex' command` |
| `SETEX s 9223372036854774 v` | `OK`, and the key is gone: Redis 8 doesn't overflow-check `ms + now`, the deadline wraps negative and counts as already expired. Java's `long` wraps identically, so this matches exactly |
| `RPUSH` onto a key with a TTL | TTL kept |
| `SET` onto a key with a TTL | TTL cleared |
| Last element popped | key and TTL gone; a later push starts with no TTL |
| `DEL` / `EXPIRE` / `PERSIST` on an expired-but-uncollected key | `0` — it's already gone |
| `LPUSH` onto an expired string | creates a list, no WRONGTYPE |

**Bug caught before it shipped.** The first version of `SET` wrote the value
and then cleared the TTL. On a key whose TTL had passed but that nothing had
collected yet, the clear step saw the stale deadline and deleted the value that
had just been written: `SET k new` → `OK`, `GET k` → nil. `set()` now expires
a stale key before writing. Regression tests at both levels (`KeyspaceTest`,
`ExpiryCommandsTest`) — reintroducing the bug fails both.

**Deliberate difference:** `EXPIRE`'s `NX XX GT LT` options are `ERR syntax
error` (not built). Any other word gets Redis's exact
`ERR Unsupported option <word>`, CR/LF-sanitised like Redis. The quoting helper
moved from `CommandHandler` to `util/ErrorText` so both use it.

**Checked:** `mvn clean test` — 414 tests; **105-command raw-socket run against
real Redis, with real time passing (0.6s and 1.2s sleeps), byte-identical**;
30-command `redis-cli` session identical except the deliberate `EXPIRE … NX`.

### RJ-35 — the naive collector, measured

*2026-12-01*

**What it is.** `ExpiryCollector`: one daemon platform thread, every 100 ms,
takes the keyspace lock and walks the *entire* expiry table
(`Keyspace.sweepExpired()`), deleting whatever is past its deadline. Naive on
purpose — the cost is proportional to the number of keys with a TTL, whether or
not any are due, and every client waits while it runs. It prints one line per
5 s (`expiry: 40 sweeps, avg 18.7 ms, max 30.3 ms, removed 0 keys`) when sweeps
are slow or keys were removed.

**`DBSIZE`** (arity 1) added as the observable — real Redis's DBSIZE counts
expired keys nothing has removed yet (checked with Redis's own active expiry
switched off), which is exactly "memory held by dead keys". Ours does the same.

**How it was measured.** Fresh server per run; keys loaded with
`redis-cli --pipe`; idle CPU from `ps` CPU-time over 10 s;
`redis-benchmark -t get -n 200000 -c 50 -r 1000000`; worst stall from
`redis-cli --latency` over 10 s. Scripts kept with the session (not in the repo).

**Steady state — keys with a 1-hour TTL, so nothing is due:**

| | baseline: 1M keys, no TTL | 1M TTL keys | 2M | 4M |
|---|---|---|---|---|
| Avg sweep (lock held) | — | 18–23 ms | 29–31 ms | 54–63 ms (worst 388) |
| Sweeps per 5 s (target 50) | — | 40 | 38 | 30–32 |
| Idle CPU, one core | 0% | 17% | 24% | 34% |
| Worst client stall | 1.5 ms | 21 ms | 33 ms | 106 ms |
| Avg PING latency | 0.26 ms | 1.7 ms | 2.9 ms | 7.5 ms |
| GET throughput | 141k/s | 125k/s | 109k/s | 98k/s |

That's the fall-over: linear cost for zero useful work. At 4M the sweep can no
longer keep its 10 Hz schedule, and a client is stuck behind the lock for up to
a tenth of a second. A server with 10M TTL keys would spend most of its time
scanning.

**Mass expiry — 1M keys with the same 30 s TTL** (deadlines spread over the
~1.5 s the load took). Three runs ours, two runs real Redis 8.10.3:

| | ours, naive scan | real Redis (active sampling) |
|---|---|---|
| All gone, relative to the last deadline | +0.03 to +0.06 s | +0.94 to +1.06 s |
| Client p99 while expiring | 15–20 ms | 15–16 ms |
| Worst client stall | 31–37 ms (one earlier run: 288 ms) | 27–29 ms |

Mass expiry is *not* where the naive scan hurts — it reclaims promptly, because
it looks at everything. Redis deliberately reclaims more slowly (bounded work
per cycle) in exchange for never scanning what isn't due. The bill for the naive
approach comes in the steady state above, every second, forever.

**Measurement mistakes caught and corrected before recording** (noted because
the first numbers were wrong):
- CPU: `ps` reports centiseconds; the first run forgot to divide by the 10 s
  window and showed "181%" for what is 18%.
- Mass expiry timing: the first runs started the clock at the *last* deadline,
  missing most of the deletions, and timed the load by `redis-cli --pipe`
  exiting — which ours delays by ~1 s (next point). Now the window opens at the
  first deadline and the load is timed by DBSIZE reaching 1M.

**Found, not fixed — raised with the user:** `redis-cli --pipe` ends with an
empty line before its final `ECHO`. Real Redis's inline protocol skips empty
lines; our parser requires every command to start with `*`, so `--pipe` loads
every key but then reports `ERR Protocol error: expected '*'` and exits 1. Same
root cause as the inline-command difference found in the phase 1 loose-end
check.

**Checked:** `mvn clean test` — 421 tests (sweep boundaries incl. deadline ==
now, DBSIZE counting uncollected keys, the collector clearing 600 of 1,000 keys
on its own thread); RJ-34's 105-command suite still byte-identical with the
collector running; DBSIZE session identical to real Redis, including both
servers' background collectors removing an expired key nobody touched.

### RJ-36 — active expiry sampling, before/after

*2026-12-01*

**Algorithm** — Redis's `activeExpireCycle`, the slow 10 Hz cycle:

1. pick 20 random keys that have a TTL, delete the expired ones;
2. if more than a quarter of the sample was expired, go again;
3. stop on a mostly-alive sample, or after a 25 ms budget (Redis's 25% of the
   tick), checked every 16 rounds like Redis.

Cost now follows how many keys are *dying*, not how many have a TTL: with
nothing due, a cycle is one sample of 20.

**O(1) random picks.** A hash map can't hand back a random entry, so the expiry
table became `ExpiryTable`: `HashMap<Key, slot>` plus parallel arrays of keys and
deadlines. Random pick = random index; remove = move the last entry into the
hole and fix its slot; the arrays shrink when they're a quarter full, so a big
expired wave gives its memory back. Not thread-safe by design — everything that
touches it holds the keyspace lock. Tested against a plain `HashMap` over 50,000
random puts/removes, checking every slot afterwards.

**Before / after** — same machine, same session; "naive" is the RJ-35 commit
built in a separate worktree:

| Keys with a 1h TTL (none due) | naive 1M | **active 1M** | naive 4M | **active 4M** |
|---|---|---|---|---|
| Idle CPU, one core | 17% | **0%** | 33% | **0%** |
| Worst client stall (`--latency`) | 26 ms | **3.1 ms** | 84 ms | **4.0 ms** |
| Avg PING latency | 1.8 ms | **0.34 ms** | 7.1 ms | **0.35 ms** |
| GET throughput | 127k/s | **138k/s** | 95k/s | **135k/s** |

(Baseline with no TTLs at all: 0% CPU, 1.5 ms worst stall, 141k GET/s — the
active collector is back at baseline.)

**Mass expiry** (1M keys, same TTL, deadlines spread over the ~1.4 s load):

| | naive | active | real Redis 8.10.3 |
|---|---|---|---|
| All gone, relative to the last deadline | +0.03–0.07 s | +1.96–3.0 s | +0.94–1.06 s |
| Client p99 while expiring | 18–21 ms | 8–24 ms | 15–16 ms |
| Worst client stall | 27–35 ms | 26–43 ms | 27–29 ms |

Sampling trades prompt reclaim for never scanning live keys, the same trade
Redis makes — but ours reclaims about 2× slower than Redis.

**Continuous churn** — 50 clients writing unique keys with a 1 s TTL at
~140k/s for 25 s, DBSIZE sampled each second (about 140k keys are alive at any
moment):

| DBSIZE, last 15 s | min | max |
|---|---|---|
| naive | 140k | 167k |
| real Redis | 161k | 172k |
| **active (ours, 25% rule)** | 241k–251k | 395k–397k |
| active, 10% rule (experiment) | 157k–169k | 268k–286k |

Flat, so no unbounded growth — but ours carries about 1.5–2.5× the live set
in not-yet-collected keys, where Redis carries ~15%.

**Why ours trails Redis — investigated, not guessed:**

- *The stop rule under sustained load.* A cycle ends on the first sample with
  ≤ 5 of 20 dead. At 60% dead that's a 0.16% chance per sample, but a cycle
  takes hundreds of samples, so cycles end early (avg 6 ms of a 25 ms budget,
  almost never budget-limited). Modern Redis stops below **10%** dead (its
  `active-expire-effort` default), not 25%; testing a 10% build cut churn
  garbage by about a third. The 25% here is the design doc's number, kept as
  specified.
- *Fast cycles.* When its estimate of dead keys is above the threshold, Redis
  also runs 1 ms "fast" cycles between event-loop iterations (as often as
  every 2 ms). Under churn that's far more collection than 10 Hz. Ours has only
  the slow cycle.
- *Per-key cost.* At 30% dead, a single cycle in isolation removes only 5–25
  keys; at 70% dead it removes up to ~50k in 25 ms. Each sample is a random hop
  into million-entry arrays plus three hash lookups on Java objects; Redis walks
  its table with a cursor in C. (Measured with a standalone harness timing
  `runCycle()` on 1M keys.)

**Open — one unexplained stall.** In 1 of 12 active mass-expiry runs the server
answered nothing for ~90 s. The collector's own log for that run shows it
working normally throughout (longest cycle 224 ms), so it wasn't holding the
lock. Not reproduced in 11 further runs, including the exact preceding
sequence, with a watchdog ready to take a thread dump. The machine was swapping
heavily at the time (3.9 GB of 5 GB swap in use, 8 GB RAM), which is the leading
suspect but unproven.

**Tests:** the cycle is runnable directly (`runCycle()`) with a seeded random, so
its rules are checked deterministically: nothing due → one sample, nothing
removed (100k keys); all dead → everything removed in one cycle; 60% dead mixed
with live keys → after 100 cycles under 30% dead remain and no live key is
touched. Plus the collector clearing keys on its own thread, and a sampling
round never deleting a key that is exactly at its deadline.

**Checked:** `mvn clean test` — 428 tests; RJ-34's 105-command suite still
byte-identical; RJ-35's DBSIZE session and phase 2 sessions identical, all with
the active collector running.

---

## Phase 3 summary

Expiry works like Redis from the outside — 105 commands byte-identical with
real time passing — and the collector went from a full scan whose cost grew
with every TTL key (17–33% CPU, stalls up to 106 ms, doing nothing useful) to
sampling that costs nothing when nothing is dying. Commands added: `EXPIRE`
`TTL` `PERSIST` `SETEX` `DBSIZE` (31 in total).

Open items, for the user to decide on:
1. Reclaim speed vs Redis — 10% stop rule and/or Redis-style fast cycles.
2. The one unexplained 90 s stall.
3. `redis-cli --pipe` exits 1 because our parser rejects its trailing empty line
   (inline protocol), found in RJ-35.
4. `EXPIRE` `NX XX GT LT` not implemented (syntax error).

---

## Cross-cutting fixes

### RJ-37 — inline protocol, Redis's protocol errors, `redis-cli --pipe`

*2026-12-01 · Bug under the phase 1 epic*

**Problem.** The parser only accepted requests starting with `*`. Real Redis
also takes the *inline* protocol — a plain line like `PING` or `SET k "a b"` —
and skips blank lines. `redis-cli --pipe` ends with a blank line before its
final `ECHO`, so every bulk load loaded every key and then failed with
`ERR Protocol error: expected '*'` and exit status 1 (found in RJ-35).

**Fix.**
- A line not starting with `*` is read up to `\n` (max 64 KB) and split by
  `InlineSplitter`, a port of Redis's `sdssplitargs`: whitespace separates;
  `"..."` takes `\n \r \t \b \a \xHH` escapes; `'...'` takes only `\'`;
  a closing quote must be followed by whitespace or the end.
- Blank lines, `*0` and `*-N` are empty requests — no reply, connection
  carries on.
- Error texts now match Redis: `invalid multibulk length`, `invalid bulk length`,
  `expected '$', got 'P'`, `unbalanced quotes in request`,
  `too big inline request`. They're written as raw bytes so a binary byte in
  `got 'x'` comes back as Redis sends it.
- Matching an odd corner exactly: a NUL inside an inline line hides the newline
  from Redis's `strchr`, so Redis keeps waiting until 64 KB pile up. Ours too.

**Deliberately stricter than Redis** (kept from RJ-17): Redis skips the two
bytes after a bulk string without checking they're `\r\n`, and assumes the
`\n` after a length line. We reject both.

**`Key` ownership**, the last phase 1 loose end, closed by decision rather than
code: `Key` doesn't copy its array, and now says why (see PHASES.md).

**Checked:** `mvn clean test` — 436 tests (new inline cases taken from real
Redis); 29 raw protocol cases against Redis, 27 byte-identical, the 2
differences are the strictness above; `redis-cli --pipe` of 100k keys exits 0
with `errors: 0` on ours, as on Redis; phase 2/3 sessions unchanged.

---

## Phase 4 — the dashboard

The constraint that shapes all of it (from DESIGN.md): the admin API must not
disturb command execution. A dashboard request that walks a million keys would
block every client behind the keyspace lock.

### RJ-38 — stats counters and `/api/stats`

*2026-12-01*

- `admin/Stats`: counters bumped as commands run — commands processed
  (`CommandHandler`), connected clients (`Server`, in/out around each
  connection). Ops/sec is the change in the command count over the last second,
  worked out by a 1 Hz timer, so reading it is free.
- `Keyspace` counts **expired keys** (Redis's `expired_keys`) in both places a
  key can expire: lazily on access and in the active collector. Plain `DEL`
  doesn't count.
- `admin/AdminServer`: the JDK's built-in `HttpServer` on port 8080, one virtual
  thread per request, read-only. `GET /api/stats` →
  `{uptimeSeconds, connectedClients, commandsProcessed, opsPerSec, keys,
  keysWithTtl, expiredKeys, heapUsedBytes, heapMaxBytes}`. Key counts are O(1)
  field reads taken under the lock for a moment — never a walk.
- `admin/Json`: a few lines of hand-rolled JSON (no library, per the project
  rules). Redis data is bytes and JSON is text: valid UTF-8 goes out as a string,
  anything else as `{"base64": …}` so the page can say "binary" instead of
  showing mangled characters.

**Checked:** 444 tests (stats over real HTTP on an ephemeral port, the expired
counter for lazy vs active vs DEL, JSON escaping); live: `opsPerSec` 148,389 and
20 clients while `redis-benchmark` ran, back to 0 afterwards; an expired key
counted.

### RJ-39 — cursor scan: `SCAN`, `KEYS`, `/api/keys`, `/api/key`

*2026-12-01*

**Why the keyspace changed shape.** A browsing cursor needs positions that
stay put. `ConcurrentHashMap` has none to offer, so the keyspace moved to
`KeyTable` — the same layout as `ExpiryTable`: a `HashMap<Key, slot>` plus
parallel key/value arrays, swap-remove, shrink at a quarter full. Everything
already ran under the keyspace lock, so it isn't concurrent by design.

**The cursor walks slots from the top down.** That one choice gives SCAN's
guarantee for free. Removing a key moves the *last* slot into the hole, and the
last slot has always been visited already — so it can show up a second time
(SCAN allows duplicates) but a key present for the whole scan is never skipped.
New keys land at the end, behind the cursor, and may or may not be returned —
also what SCAN promises. Expired keys met during a scan are deleted and skipped.
`KeyspaceScanTest` checks the guarantee over 300 seeded trials with random
adds and removes between every batch.

**`SCAN cursor [MATCH p] [COUNT n] [TYPE t]`** (arity -2) and **`KEYS pattern`**
(arity 2). Glob matching is a line-for-line port of Redis's `stringmatchlen`
(reversed `[z-a]` ranges, unclosed `[` matching nothing, `\` escapes, a
trailing `\` comparing literally), plus Redis's shortcut that a lone `*`
matches *everything* — including the empty key, which the matcher itself
wouldn't.

Checked against real Redis: 29 `KEYS` patterns over 20 keys (binary and empty
ones included) return the same sets; 12 SCAN argument errors byte-identical
(`ERR invalid cursor`, COUNT < 1 → syntax error, `NOVALUES` text…); 8 full SCAN
iterations with MATCH / COUNT / TYPE combinations return the same key sets.
Cursor *values* differ by design — Redis's are reversed hash-bucket indexes,
ours are slot positions; clients treat both as opaque.

**Admin endpoints** — both do bounded work under the lock and build JSON after
releasing it (nothing is ever written to an HTTP client while the lock is held,
not even a 404):
- `GET /api/keys?pattern=&cursor=&count=&type=` — one scan step (count capped
  at 1,000 slots) → `{cursor, keys: [{key, type, ttl}]}`.
- `GET /api/key?key=` — the value by type: string (first 4 KB), list / set
  (first 100), hash (first 100 pairs), zset (first 100 with Redis-formatted
  scores), plus `length` and `truncated`. Hash and set got size-limited
  accessors so a million-field hash isn't walked to show 100.
- Query strings are percent-decoded straight to bytes, so `?key=%FFk` reaches
  the binary key `0xFF 'k'`; non-UTF-8 bytes come back as base64.

**Measured on 1M keys** (another client PINGing throughout):

| | ours | real Redis |
|---|---|---|
| `KEYS *` — worst stall for other clients | 663 ms | 289 ms |
| full `SCAN COUNT 100` — worst stall | 8.2 ms | 3.6 ms |

Ours stalls longer on `KEYS` partly because the ~20 MB reply is written to the
socket *while the lock is held*: the reply buffer is 8 KB, so a huge reply
flushes repeatedly inside the command. That affects any huge reply
(`LRANGE 0 -1` on a long list too) — noted for phase 6, where the event loop
writes replies after the command finishes.

**Checked:** `mvn clean test` — 494 tests; live `curl` of both endpoints and
`redis-cli SCAN`.

### RJ-40 — `/api/stream` and the dashboard page

*2026-12-01*

**Server side.**
- A 1 Hz sampler keeps the last 120 stats snapshots (two minutes), so a page
  opened now has a history to draw immediately.
- `GET /api/stream` — server-sent events: the history first, then each new
  snapshot as it's taken. Every open page is a virtual thread parked on a
  `ReentrantLock` condition between snapshots — not `synchronized`/`wait`,
  which would pin a carrier thread per open page on a Java 21 runtime (the same
  reasoning as the keyspace lock).
- `GET /` serves the page from the classpath (`src/main/resources/dashboard/`).
- Snapshots gained a `time` field (unix ms) for the chart's x-axis.

**The page** (`dashboard/index.html`, one file, plain HTML/CSS/JS):
- Stat tiles: ops/sec, clients, keys, keys with a TTL, expired total, heap.
- Three charts, one unit each (no dual axes): ops/sec; key count — all keys and
  keys with a TTL, two series with a legend *and* direct end-of-line labels;
  keys expired per second, where expiry waves show up.
- Hand-drawn SVG: 2 px lines, recessive grid, hover crosshair + tooltip.
  Colours from the data-viz skill's validated reference palette (blue / orange,
  separate dark-mode steps); the validator passed both modes, with a contrast
  warning on light-mode orange that the direct labels satisfy.
- Key browser: pattern + type filter, steps the SCAN cursor until a screenful
  turns up (sparse patterns give empty pages — normal for SCAN), "More" to
  continue. Click a key → value inspector by type, with "binary: hex…" for
  non-UTF-8 data. Keys go back to the server percent-encoded byte by byte.

**Checked so far:** 497 tests (stream: history then live snapshots over a raw
socket; history cap; page served; 404 elsewhere); the page's script parses
(`node --check`); `redis-cli --pipe` of 300k keys loaded cleanly.

**Not yet checked — the ticket's "done when":** watching expiry waves live in a
browser. A run with three waves (100k keys each, TTLs 5/10/15 s) was cut short:
the stream showed wave 1 starting to be collected (~300 keys/s in the first
seconds — the slow start of the 25% stop rule again), then nothing for ~17
minutes, then everything gone. macOS's power log shows the laptop woke from
sleep at 15:26:37, so the gap was the machine sleeping, not the server. (A sleep
like that may also explain the unexplained 90 s stall in RJ-36; unconfirmed.)

**Rerun with the laptop kept awake** (`caffeinate`), recording the same
stream the page draws — keys expired per second:

```
  0– 4s  0                       nothing due yet
  5– 9s  121–262 /s              wave 1 (5 s TTL) due, collected slowly
 10s     53,769                  wave 2 due → dead share well past 25%
 11–14s  27,070 → 5,793
 15s     154,133                 wave 3 due
 16s     42,191 → 0 keys left
```

The three waves show up — and so does the 25% stop rule's slow start from
RJ-36: while only a third of TTL keys are dead, cycles keep ending early and
wave 1 crawls along at ~200 keys/s until wave 2 pushes the dead share up.
That's exactly what the dashboard is for. (Phase 8 revisits the rule.)

The by-eye check in a real browser — charts, hover, dark mode, key browser —
is left to the user; Claude has no browser in this session. Everything the
page plots was verified from the stream, the page's script parses, and its
endpoints are covered by tests.

---

## Phase 4 summary

A read-only window onto the server that never holds it up: counters instead of
walks, a SCAN cursor with bounded steps instead of KEYS, capped value previews,
no HTTP writes under the lock, and a live page fed by server-sent events.
Commands added: `SCAN` `KEYS` (33 in total).

---

## Phase 5 — persistence

### RJ-41 — the AOF: three fsync policies, replay, and group commit

*2026-12-01*

**What goes in.** Every command declares `isWrite()`; after a write runs without
an error reply (and without WRONGTYPE), `toLog()` says what to append, in RESP.
Most commands log themselves as sent. Commands with *relative* time log
*absolute* time, read back from the keyspace after they ran: `EXPIRE` →
`PEXPIREAT key <ms>` (or `DEL key` if it deleted), `SETEX` →
`SET` + `PEXPIREAT`. Replaying next week then doesn't hand every key a fresh
TTL. `PEXPIREAT` was added as a command (arity -3; any 64-bit time; checked
against real Redis). All our writes validate before changing anything, so "no
error reply" reliably means "it happened". Reads are never logged.

**Replay on startup** goes through the normal command path with logging off.
A file that stops mid-command (process died mid-write) is cut back to the last
whole command with a message, like Redis's `aof-load-truncated`; any other
damage refuses to start. `ByteReader` now counts consumed bytes to know where
the last whole command ended.

**Configuration**, Redis-style flags: `--appendonly yes --appendfsync
always|everysec|no --dir <path>`, plus `--port` and `--admin-port`.

**First measurement, and why it was bad.** The first version wrote (and for
`always`, fsynced) each command while holding the keyspace lock:

| SET, 50 clients | ours (per command) | real Redis 8.10.3 |
|---|---|---|
| AOF off | 134k ops/s | 163k |
| `no` | 72k | 136k |
| `everysec` | 80k | 142k |
| `always` | **365** | **7,168** |

Redis's event loop gives it *group commit* for free: it runs every ready
client's command, writes the AOF buffer once, fsyncs once, then replies to all
of them. Ours made 50 clients queue for 50 separate ~2.7 ms fsyncs — and did it
holding the lock, so even reads waited.

**Group commit.** `Aof.append()` only copies the command into a buffer (under
the keyspace lock, so order is the order commands ran) and returns a position.
After the keyspace lock is released, the client calls `waitFor(position)`
before its reply goes out. Whoever gets there first writes everything buffered
so far in one `write()` (+ one fsync for `always`) and everyone it covered goes
free together. The disk is never touched under the keyspace lock.

| SET, 50 clients (2 runs) | before | **group commit** | real Redis |
|---|---|---|---|
| AOF off | 134k | 126–137k | 163k |
| `no` | 72k | **102–106k** | 136k |
| `everysec` | 80k | **103–114k** | 142k |
| `always` | 365 | **8,595–9,079** | 7,168 |

One difference from Redis, stated plainly: Redis sends *every* reply after the
fsync, including reads; ours holds back only the writer's reply, so another
client can read a value that a power cut could still take away. Writers never
get an acknowledgement for something not yet durable.

**`kill -9` under sustained writes** (4 clients, killed after 2 s, restarted on
the same AOF, every acknowledged key checked):

| policy | runs | acknowledged writes lost |
|---|---|---|
| `always` | 3 (≈1,500 writes each) | 0 |
| `everysec` | 3 (≈130,000 each) | 0 |
| `no` | 3 (≈130,000 each) | 0 |

DBSIZE was sometimes 1–3 *above* the acknowledged count: writes that reached
the log but whose replies were cut off by the kill — allowed. The limit of the
test: `kill -9` kills the process, not the machine, and every acknowledged
write was already in the OS. The policies only differ when the OS goes down
(power, kernel panic) — `always` loses nothing, `everysec` up to ~1 s, `no`
whatever the page cache held — which can't be simulated on a laptop. Replaying
130k commands took 82 ms.

**Checked:** `mvn clean test` — 516 tests (log contents byte for byte; reads
and failed writes not logged; absolute TTLs; replay reproduces all five types
and expires TTLs at the right moment; truncated tail cut back; corrupt file
refused; binary values; exact positions; 16 concurrent clients under `always`
all in a file that replays to 800 keys).

### RJ-42 — AOF rewrite: `BGREWRITEAOF`

*2026-12-01*

**The problem it solves:** the AOF records history, so it grows forever — 500
SETs of one key are 500 lines. A rewrite replaces it with the fewest commands
that rebuild the data as it is now.

**How, without `fork()`.** Redis forks; the child writes the file from a
copy-on-write view while the parent keeps serving. Java can't, so:

1. **Freeze** (the pause): holding the keyspace lock, every live key is
   serialized to commands in memory — `SET`; `RPUSH` / `HSET` / `SADD` / `ZADD`
   64 items per command (Redis's `AOF_REWRITE_ITEMS_PER_CMD`); `PEXPIREAT` for
   TTLs; expired keys left out — and at the same moment the AOF starts copying
   every new append into a rewrite buffer. Same lock, same instant, so the frozen
   data and the buffer meet exactly.
2. **Write** (no lock): a background thread writes the frozen bytes to
   `appendonly.aof.rewrite` and fsyncs it.
3. **Swap** (AOF locks only, a few ms): the rewrite buffer goes on the end, fsync,
   atomic rename over `appendonly.aof`, and appends carry on into the new file.
   Writes still sitting in the group-commit buffer are already covered by the
   new file, so their clients are released without a second write.

Works with appendonly off too (it just writes a fresh file), like Redis. A
second `BGREWRITEAOF` while one runs gets Redis's
`ERR Background append only file rewriting already in progress`.

**Measured at 1M keys** (data loaded twice, so 2M log entries; another client
PINGing throughout):

| | ours | real Redis 8.10.3 |
|---|---|---|
| Pause for every client | **241–250 ms** (the freeze) | **2 ms** (`latest_fork_usec`) |
| Worst stall seen by another client | 243–253 ms | 13.5 ms |
| Writing the file | 54–119 ms, off the lock | in the child process |
| File size | 82 MB → 41 MB | — |

That's the cost of not having `fork()`, as a number: a quarter of a second of
total stop per million keys, where Redis pays 2 ms. RJ-43 measures the same
freeze for snapshots and looks at whether copy-on-write is worth building.
Restarting on the rewritten file replayed 1M commands in 344 ms.

**Checked:** `mvn clean test` — 523 tests: all five types and TTLs survive a
rewrite; 500 overwrites collapse to one line; 200-item list → 4 `RPUSH`es of
up to 64; writes *between* freeze and swap and *after* the swap all survive
(including a `DEL` of a key that was in the frozen data); expired keys left out;
appendonly-off mode; the command's replies.

### RJ-43 — snapshots: `SAVE`, `BGSAVE`, load on startup

*2026-12-01*

**The format** (`persistence/Snapshot`, documented in the class): `"RJDB"`,
version 1, then per key a type byte, the key, the deadline (unix ms, -1 for
none) and the value — strings as bytes; lists and sets as count + items;
hashes as count + field/value pairs; zsets as count + member + the score's raw
64-bit pattern, so `0.1`, `-inf` and `5e-324` come back bit-for-bit. Then
`0xFF` and a CRC32 of everything before it. Lengths are 4-byte big-endian.
Not RDB, by decision — our replica (phase 7) only ever talks to our master.

**Commands** (`command/server/`, checked against real Redis): `SAVE` (arity 1,
`+OK`, everyone waits — the disk write included, as in Redis) and `BGSAVE`
(arity -1, `+Background saving started`; `ERR Background save already in
progress`; `SCHEDULE` accepted — with no fork to wait for it just starts;
anything else `ERR syntax error`). Both write to a temp file, fsync and rename,
so a crash mid-save leaves the previous snapshot whole.

**Startup:** with appendonly on, the AOF is the truth (as in Redis); otherwise
`dump.rjdb` is loaded if present. A bad checksum, truncation or the wrong magic
refuses to start rather than coming up with part of the data. Keys whose
deadline passed while on disk are skipped.

**The pause** (BGSAVE freezes the data under the lock, then writes off it):

| | ours — freeze | real Redis — fork |
|---|---|---|
| 100k keys | 46–48 ms (worst client stall 55–56 ms) | 18 ms fork (worst 19 ms) |
| 1M keys | 128–131 ms (worst 137–139 ms) | 5 ms fork (worst 13.5 ms) |
| writing the file | 8 ms / 29–34 ms, off the lock | in the child |

(The 100k freeze is probably inflated by a cold JVM — it's barely a third of
the 1M figure.) A snapshot of 1M keys is 32 MB (the rewritten AOF was 41 MB)
and loads in 222 ms.

**Copy-on-write — decided against for now, with the numbers above.** What it
would take: a snapshot "epoch"; a background thread walking keys and writing
each one; and *before any write touches a key the walk hasn't reached*, saving
that key's old value first. The catch is in the code we have: commands fetch a
value and mutate the collection *in place* (`list.pushLeft(...)`), so every
mutating command would need a get-for-write path that triggers the save — a
change across all 16 write commands and the keyspace API, for a pause of
~0.13 ms per thousand keys. Worth building if datasets grow to tens of millions
of keys or the pause shows up in p99 under real traffic; today it doesn't pay.
The same mechanism would remove the 241–250 ms AOF-rewrite freeze from RJ-42.

**Checked:** `mvn clean test` — 530 tests: every type round-trips (binary
keys/values, TTLs, exact zset doubles, intset and listpack set order, hash
order); keys expired while on disk skipped; a flipped byte, a truncated file
and a non-snapshot are all refused; the byte layout matches the documented one;
the commands' replies; no temp file left behind. Live: restart on a 1M-key
snapshot.

---

## Phase 5 summary

The server now survives restarts two ways — an append-only log with Redis's
three fsync policies and a compacting rewrite, and point-in-time snapshots in
our own checksummed format. The two findings worth keeping: **group commit**
(one fsync per batch, outside the lock) took `fsync always` from 365 to ~9,000
SET/s, ahead of real Redis's 7,168 on this machine; and **the price of no
`fork()`** is a stop-the-world freeze — 128–131 ms per million keys for a
snapshot, 241–250 ms for an AOF rewrite — where Redis pays 2–5 ms. Commands
added: `PEXPIREAT` `BGREWRITEAOF` `SAVE` `BGSAVE` (37 in total).

---

## Phase 6 — the concurrency experiment

### RJ-44 — incremental RESP decoder (and RJ-29)

*2026-12-01*

**Why.** A non-blocking server gets bytes in whatever pieces the network
delivers, so it can't *pull* bytes the way the blocking parser did. The parser
is now push-style: `RespDecoder.feed(bytes)` and `next()`, which returns a whole
request or `null` for "need more". It's a state machine over the unconsumed
input (start → count line → `$` → length line → bulk data → CR → LF, plus the
inline path), with exactly the old rules and error texts.

**One implementation for both models.** `RespParser` (blocking) is now a loop:
read whatever the socket has (`ByteReader.readSome`), feed it, take requests
out. So every existing parser test — partial reads, 0xFF bytes, every framing
error, mid-command EOF — now exercises the decoder, and the event loop (RJ-45)
gets the same behaviour for free. The AOF loader takes its truncation point from
the decoder's `completedBytes()`.

**RJ-29 closed** (parked under phase 8 since October). `ByteReader.readN`
allocated the full declared length the moment a bulk header arrived, so idle
clients sending `*1\r\n$16777216\r\n` could exhaust the heap (~171 clients did
it in the original report). Bulk data now goes into a buffer that starts at
≤ 1 KB and doubles as bytes actually arrive, never beyond the declared length.
`readN` is gone.

| 300 clients each sending only a 16 MB bulk header | before | now |
|---|---|---|
| heap | would need ~4,800 MB → `OutOfMemoryError` | **20 MB** |
| server | dropped connections | still answering `PING` |

**Checked:** `mvn clean test` — 534 tests: all the old parser tests through the
new decoder; 500 random splits of a mixed pipeline (bulk, inline, blank, `*0`,
empty bulk, quoted inline) decode identically to feeding it whole; half a
request is not "idle"; a 3 MB bulk fed in 64 KB pieces arrives intact; the
RJ-29 header-only case holds ≤ 1 KB. Live: the RJ-29 reproduction above; 28/29
protocol cases byte-identical to Redis (the 29th is the deliberate strict
framing); phase 2/3 sessions and the sorted-set and expiry raw suites unchanged.

### RJ-45 — the single-threaded NIO event loop (`--io eventloop`)

*2026-12-01*

**What it is** (`net/EventLoop`): one thread, one `java.nio.channels.Selector`,
every socket non-blocking — Redis's model. Each pass of the loop:

1. **read** every ready client until its socket is empty, feed its
   `RespDecoder` (RJ-44), run each whole command into that client's in-memory
   reply buffer;
2. **one AOF wait for the whole pass** — with `fsync always`, one fsync for
   however many clients wrote, exactly what Redis's `beforeSleep()` does;
3. **write** the replies non-blocking; whatever a socket won't take yet waits
   for `OP_WRITE`, which is only asked for while something is pending.

Everything else is shared with the thread model: the same commands, the same
`CommandHandler` (it gained a "defer AOF waits" mode so the loop can wait once
per batch), the AOF, the expiry collector and the admin API. Commands still take
the keyspace lock, but only the collector and admin threads ever compete for it
here.

Details that mattered:
- **Protocol errors:** the error goes out, then the socket is half-closed and
  input is read and dropped for up to 1 s before closing — otherwise unread
  input makes the kernel send a reset and the client never sees the error (the
  thread model's 1 s drain, done without blocking).
- **Clients vanishing mid-command** just get closed; nobody else notices.
- **`TCP_NODELAY`** on in both models now, as Redis does, so the benchmark
  compares the models and not Nagle's algorithm.
- Pick with `--io threads` (default for now) or `--io eventloop`.

**Same behaviour as the thread model** — every check rerun against the loop:
phase 2/3 `redis-cli` sessions identical to real Redis (bar the known `EXPIRE …
NX`); 28/29 protocol cases byte-identical (the 29th is the deliberate strict
framing); the 105-command expiry suite and the 104-command wrong-type suite
byte-identical; the sorted-set suite with only its 2 known differences; a
`redis-cli --pipe` load clean; `kill -9` under load with `always` and
`everysec` — 0 acknowledged writes lost in 4 runs.

**One thing it fixed on the way:** the RJ-39 finding. Replies are built in
memory and written after the command finishes, never to a socket under the lock:

| `KEYS *` on 1M keys — worst stall for another client | |
|---|---|
| thread model | 663 ms |
| **event loop** | **127 ms** |
| real Redis | 289 ms |

**Checked:** `mvn clean test` — 542 tests, including `EventLoopTest` over real
sockets: commands and inline; a 1,000-command pipeline answered in order; 50
concurrent clients × 200 pushes to one list = exactly 10,000; a 1.5 MB reply
that has to go out through partial writes arrives whole; a protocol error is
answered and then the connection closes, and the server keeps serving others;
a client dying mid-command hurts nobody; under `fsync always`, 10 clients ×
30 acknowledged writes all replay from the log.

### RJ-46 — the experiment: virtual threads vs the event loop

*2026-12-01*

**Setup.** `redis-benchmark -t set,get -r 100000` against `--io threads`,
`--io eventloop` and real Redis 8.10.3 (the control) at 1 / 10 / 50 / 200 /
1,000 connections, without pipelining (`-P 1`) and with 16 requests per round
trip (`-P 16`); 200k requests per run (50k for the single-connection
unpipelined case); the whole matrix twice — 120 measurements. Same laptop
(Apple Silicon, 8 GB), `caffeinate` on, nothing else running. Cells show the
range over the two passes.

**A bug found first.** The first pass hung for 50 minutes at 1,000 connections
on the thread model. A thread dump showed 993 server threads all idle, waiting
to read — only 993 of 1,000 connections had ever been established.
`new ServerSocket(port)` uses Java's default accept backlog of **50**; with 1,000
clients connecting at once the kernel dropped the overflow and `redis-benchmark`
waited forever for the missing 7. Now 511, Redis's `tcp-backlog` (the event loop
already used 511).

**GET, no pipelining** — ops/sec, p99:

| conns | threads | event loop | real Redis |
|---|---|---|---|
| 1 | 38k · 0.04 ms | 45–52k · 0.03 ms | 7–13k · 0.12–0.66 ms |
| 10 | 89–140k · 0.10–0.22 | 138–162k · 0.06–0.23 | 54–62k · 0.29–0.40 |
| 50 | 125–131k · 0.63–1.46 | 156–163k · 0.36–0.62 | 121–157k · 0.78–0.84 |
| 200 | 101–135k · 2.2–4.5 | 122–166k · 0.9–4.9 | 139k · 2.3–5.3 |
| 1000 | 88–138k · 10–18 | 142–174k · 7.2–9.7 | 144–168k · 9.7–12.8 |

**GET, 16 pipelined:**

| conns | threads | event loop | real Redis |
|---|---|---|---|
| 1 | 265–280k · 0.04–0.06 | 530–628k · 0.03–0.04 | 162–164k · 0.25–0.29 |
| 10 | 514–579k · 0.24–0.49 | 1.06–1.61M · 0.13–0.54 | 653k · 0.51–0.59 |
| 50 | 402–568k · 1.9–5.4 | 1.26–1.57M · 0.53–1.57 | 0.99–1.28M · 0.99–1.68 |
| 200 | 431–602k · 7.8–12.6 | 0.57–1.32M · 5.9–18.8 | 1.15–1.20M · 7.4–14.0 |
| 1000 | 510–561k · 55–124 | 1.16–1.18M · 27–30 | 1.38–1.47M · 23–26 |

**SET, no pipelining:**

| conns | threads | event loop | real Redis |
|---|---|---|---|
| 1 | 33–35k · 0.06 | 42–44k · 0.04 | 11k · 0.27–0.28 |
| 10 | 114–132k · 0.14–0.21 | 162–174k · 0.08–0.09 | 55–60k · 0.31–0.36 |
| 50 | 132–143k · 0.73–0.89 | 128–162k · 0.19–1.44 | 123–160k · 0.53–0.71 |
| 200 | 107–120k · 3.0–4.2 | 84–168k · 0.9–12.7 | 136–151k · 2.9–3.7 |
| 1000 | 75–135k · 9.3–29.8 | 109–172k · 7.1–25.7 | 149–163k · 9.7–13.2 |

**SET, 16 pipelined:**

| conns | threads | event loop | real Redis |
|---|---|---|---|
| 1 | 253–255k · 0.04–0.06 | 510–526k · 0.05 | 76–139k · 0.37–0.79 |
| 10 | 569–619k · 0.26–0.27 | 1.04–1.59M · 0.14–0.49 | 573–623k · 0.33–0.34 |
| 50 | 405–581k · 1.5–7.3 | 1.32–1.61M · 0.52–1.53 | 617–985k · 0.92–5.3 |
| 200 | 380–597k · 7.9–16.6 | 0.57–1.61M · 5.4–78 | 816–952k · 5.6–6.2 |
| 1000 | 506–544k · 28–126 | 1.18–1.41M · 20 | 1.16M · 28–29 |

**`fsync always`** (SET, AOF on, 10k requests, 2 runs each):

| conns | threads | event loop |
|---|---|---|
| 1 | 333–342/s | 329–342/s |
| 50 | 8.7–9.0k/s | 8.8k/s |
| 200 | 17.9–19.2k/s · p99 41 ms | 21.7–27.2k/s · p99 27–29 ms |

**What it says.**

1. **There is no crossover on this workload: the event loop matches or beats
   virtual threads at every connection count.** The thread model won a single
   run twice (SET at 50 and 200, unpipelined) but lost the other pass of the
   same cells and every other comparison.
2. **Why threads don't win — the lock.** Every command runs under the one
   keyspace lock (RJ-22), so virtual threads never execute commands in
   parallel; all they add is a wake-up, a lock hand-off and separate read and
   write syscalls per command. The loop reads a socket's whole batch in one
   syscall, runs it, and writes all the replies in one more.
3. **Pipelining shows it most clearly:** 2–3× (1.0–1.6M vs 0.4–0.6M ops/s),
   because the loop's per-batch costs are shared by 16 requests while the
   thread model still hands the lock over per command.
4. **Tail latency at 1,000 connections** is where threads hurt most: p99
   55–124 ms pipelined vs 27–30 ms — the scheduler deciding which of 1,000
   runnable threads gets the lock next.
5. **With `fsync always` the disk decides** and the models tie until 200
   connections, where the loop's one-fsync-per-pass gets bigger batches
   (22–27k vs 18–19k SET/s).
6. **When would threads win?** Only if commands could run in parallel — which
   needs finer-grained locking (per key or per shard) and gives up Redis's
   "each command runs alone" guarantee. Redis's answer is the same: one thread
   for commands, extra threads only for I/O (`io-threads`).

The event loop is now the default (`--io eventloop`); `--io threads` stays for
comparison.

**About the real-Redis column — read with care.** Real Redis is slower than
ours at 1–10 connections (7–13k at one connection, p99 up to 0.66 ms) and only
draws level from 50. Possible causes include Redis's own client handling on
macOS; this wasn't investigated, and it isn't evidence of being "faster than
Redis" — at high connection counts Redis keeps the better tail latency for
unpipelined traffic. Phase 8 profiles the gap properly.

---

## Phase 6 summary

Two I/O models behind one switch, sharing one decoder (which also fixed the
RJ-29 memory bug), one command layer and one persistence layer — and an
experiment with a result: on this workload the single-threaded event loop wins
or ties everywhere, for a reason that can be stated (a global lock leaves threads
all overhead, no parallelism). The event loop is the default.

---

## Phase 7 — replication

Our own format end to end (decided): a replica of this server talks to a master
of this server, not to real Redis. The protocol keeps Redis's shape — `PSYNC`,
`+FULLRESYNC`, `+CONTINUE`, a replication ID and byte offsets.

### RJ-47 — the master side

*2026-12-01*

- **One stream.** Every write that went through produces its log entries once
  (`Command.toLog`, the same absolute-TTL entries the AOF gets) and
  `CommandHandler` hands them to the AOF *and* to `ReplicationMaster.propagate`,
  under the keyspace lock — so the stream is in exactly the order commands ran.
- **Offsets and a backlog.** The stream has a 40-hex-char `replid` and a byte
  offset; the last 1 MB lives in a ring buffer (`Backlog`).
- **`PSYNC <replid> <offset>`** (arity -3): on our history and still in the
  backlog → `+CONTINUE <replid>` and the missed bytes; otherwise →
  `+FULLRESYNC <replid> <offset>`, `$<len>`, a snapshot in our `.rjdb` format,
  then the stream from that offset. Decided and snapshotted under the keyspace
  lock, so nothing written afterwards can slip in between the snapshot and the
  stream.
- **Hand-over.** After `PSYNC` the connection stops being a client. The command
  raises a `HandOver`; the event loop cancels the key, flips the channel to
  blocking and gives it a dedicated feeder thread (in the thread model the
  client's own thread becomes the feeder). The master only *queues* bytes for a
  replica; its feeder writes them. A slow replica slows only itself — and one
  more than 64 MB behind is cut loose to reconnect and resync (Redis's
  `client-output-buffer-limit` idea).
- **`ROLE`** (arity 1): `["master", offset, [[address, port, sent offset]]]`.

**Checked:** 551 tests — the backlog against a plain copy of the stream over 2,000
random appends (with wrap-around); failed writes not propagated; full resync
carries the snapshot then only later writes; partial resync carries exactly the
missed bytes; a foreign replid or an offset already overwritten → full; `PSYNC`
writes no normal reply and hands over; a replica 70 MB behind is dropped. Live,
in both I/O models: raw `PSYNC ? -1` → `+FULLRESYNC <id> 63` + a 61-byte
snapshot, a write from another client arrives on the stream, `ROLE` shows the
replica, and reconnecting at offset 63 → `+CONTINUE` + exactly the 27 missed
bytes.

### RJ-48 — the replica side

*2026-12-01*

- **`REPLICAOF host port`** / **`REPLICAOF NO ONE`** (arity 3) and
  **`--replicaof host port`** at startup. Replies checked against real Redis:
  `+OK`, `+OK Already connected to specified master`, `ERR Invalid master port`;
  `NO ONE` keeps the data, stops following and starts a new replication history.
- **`ReplicaLink`**, one thread: connect, `PSYNC <replid> <offset>` (`? -1` the
  first time), then either `+FULLRESYNC` — clear the keyspace and load the
  snapshot under the lock, as Redis loads an RDB — or `+CONTINUE`. Then the
  stream is fed through a `RespDecoder` and each command applied by a handler
  with no master of its own; the offset advances by each whole command's bytes.
  If the link drops it waits a second and asks to continue from its offset.
- **Read-only:** a client write on a replica gets Redis's exact
  `READONLY You can't write against a read only replica.` The master's stream
  arrives through a separate handler, so it's never refused.
- **`ROLE`** on a replica: `["slave", host, port, state, offset]`, states as
  Redis names them (`connect`, `connecting`, `sync`, `connected`).
- With appendonly on, a replica rewrites its own AOF after a full resync, so the
  file describes the new data (one shared rewriter, so it can't overlap a
  `BGREWRITEAOF`).

**Deliberate differences from Redis:**
- *Expiry on replicas.* Redis replicas never expire keys themselves; they wait
  for the master's `DEL`. Ours run their own expiry — safe because every TTL in
  the stream is an absolute timestamp (`PEXPIREAT`), so both sides expire at the
  same moment on the same clock. Across machines, clock skew would show up as
  slightly different expiry moments.
- *No chained replication:* `PSYNC` against a replica is refused.

**Checked:** 555 tests — `ReplicationTest` runs a real master event loop and a
real replica link in one JVM, the replica talking to the master through a
proxy the test can cut: a new replica gets all five types and TTLs, then every
later write and delete; client writes on the replica are refused until
`REPLICAOF NO ONE`; **a cut link reconnects with a partial resync** (one
reconnect, still one `+FULLRESYNC` total); **falling further behind than the
1 MB backlog** (1.6 MB written while the proxy refuses connections) ends in a
second full resync with all data present. Live with two servers (6379 master,
6382 replica): full resync at startup, types and TTL across, live `SET`/`DEL`
arrive, `READONLY`, `ROLE` offsets equal on both sides, every `REPLICAOF`
reply.

### RJ-49 — replication under load

*2026-12-01*

Two real processes: master on 6379, replica on 6382 (`--replicaof 127.0.0.1
6379`), both event loops. Load: `redis-benchmark` SET + LPUSH + RPUSH, 50
clients each (150 total), over 50,000 random keys. Consistency is checked key by
key: every key's type and full value (`GET` / `LRANGE`) on both servers, once
the replica's offset equals the master's.

**A crash found first.** The first kill-and-restart run left the master
unresponsive. Its log: `ConcurrentModificationException` at `EventLoop.run` —
the event loop's thread had died. The hand-over to a replica feeder called
`selector.selectNow()` (needed to finish cancelling the key) *while the loop was
still iterating the selected keys*; with other clients busy in the same pass,
that modified the set under the iterator. The in-JVM tests never had other
clients active at the moment of a `PSYNC`, so they never hit it. Fix: the
hand-over only cancels the key and queues the client; after the pass, one
`selectNow()` completes all cancels and the feeders start. New regression test:
a replica `PSYNC`s five times while 20 clients write — it fails (read timeout,
dead loop) on the old code and passes on the fix.

**Results** (2 runs each):

| | run 1 | run 2 |
|---|---|---|
| Steady load: stream rate | 7.6 MB/s | 5.8 MB/s |
| Replica lag (median / max over ~20 samples) | 45.5 / 144 KB | 41.1 / 58 KB |
| Keys differing after 10 s of load | **0** of 50,001 | **0** of 50,000 |
| `kill -9` replica at 3 s, restart at 5 s, load until 10 s → keys differing | **0** of 50,001 | **0** of 50,001 |

Lag is sampled replica-first, so each sample is an upper bound; ~45 KB at
6–8 MB/s is roughly 6–8 ms of writes behind. The restarted replica comes back
with a full resync (it keeps no replication state on disk) and catches up while
the load is still running.

**Full resync at 1M keys** (`REPLICAOF` on a freshly started replica, until
`ROLE` says `connected`):

| | run 1 | run 2 |
|---|---|---|
| Master: snapshot under the lock | 156 ms | 172 ms |
| Replica: load 32 MB | 227 ms | 239 ms |
| Total, including the replica JVM starting | 1,133 ms | 1,162 ms |

The master's pause is the same stop-the-world freeze as `BGSAVE` (RJ-43) — the
no-`fork()` cost again.

**What's covered and what isn't:** consistency under sustained writes; replica
killed and restarted (full resync); link cut and resumed (partial resync — in
`ReplicationTest` via the proxy); replica further behind than the backlog (full
resync — also `ReplicationTest`). Not handled, by design and stated: a master
restart gives the replica a new replid and therefore a full resync (no persisted
replication state); asynchronous replication means a write acknowledged by the
master can be lost if the master dies before the replica receives it — the same
trade Redis makes.

---

## Phase 7 summary

Master → replica replication in our own format with Redis's protocol shape:
replication ID + byte offsets, a 1 MB backlog for partial resyncs, snapshot +
stream for full ones, slow replicas isolated on their own threads, read-only
replicas, automatic reconnect. Proven under load across two processes (0
differing keys, including a `kill -9`), and the load test found and fixed a real
event-loop crash. Commands added: `PSYNC` `ROLE` `REPLICAOF` (40 in total).

---

## Phase 8 — measure and write it up

### RJ-50 — reproducible benchmarks against real Redis

*2026-12-01*

`bench/bench.py` — standard library only. It builds the project, starts this
server (port 7379) and real Redis (7380) side by side in a temp directory, runs
the measurements and stops both. Anyone with a JDK, Maven and Redis installed
can rerun the table:

```
python3 bench/bench.py throughput
python3 bench/bench.py memory
```

**Throughput** — 50 connections, 200k requests per run, median of 3 runs, keys
drawn from 100k; p99.9 read from `redis-benchmark`'s full percentile table
(its summary stops at p99):

| test | pipeline | server | ops/sec | p50 ms | p99 ms | p99.9 ms |
|---|---|---|---|---|---|---|
| GET | 1 | this server | 154,799 | 0.143 | 1.015 | 4.023 |
| GET | 1 | Redis 8.10.3 | 173,762 | 0.143 | 0.639 | 2.263 |
| GET | 16 | this server | 2,222,222 | 0.255 | 0.871 | 1.567 |
| GET | 16 | Redis 8.10.3 | 1,960,784 | 0.303 | 1.799 | 3.895 |
| SET | 1 | this server | 173,160 | 0.143 | 0.631 | 4.119 |
| SET | 1 | Redis 8.10.3 | 162,338 | 0.143 | 0.719 | 7.359 |
| SET | 16 | this server | 1,234,568 | 0.511 | 4.703 | 5.535 |
| SET | 16 | Redis 8.10.3 | 1,204,819 | 0.583 | 0.783 | 1.703 |

Throughput is level with Redis at this concurrency on this machine (±13%,
either way). The difference is in the tails: our worst cases are worse in two
of the four rows (GET p99.9, pipelined SET p99) — which is where JVM pauses
would show up; RJ-51 profiles it. One machine, one run of three: these are the
numbers the script produces here, not a general ranking.

**Memory per key** — 200,000 keys per type, ours measured as live heap after a
full GC (`jcmd GC.run`), Redis as the change in `used_memory`:

| type | this server | Redis | ratio |
|---|---|---|---|
| string (16-byte value) | 201 B | 80 B | 2.5× |
| list of 10 | 759 B | 176 B | 4.3× |
| hash of 10 | 1,431 B | 208 B | 6.9× |
| set of 10 | 1,210 B | 176 B | 6.9× |
| zset of 10 | 2,654 B | 208 B | 12.8× |

Why the gap grows with collections: Redis stores small collections as one
packed byte array (*listpack*) — ten members cost little more than their bytes.
Ours is an object per member: a `byte[]` (16-byte header + data, padded to 8),
a `Key` wrapper for hash/set/zset members, a `HashMap` entry, and for zsets a
skip-list node with its `next`/`span` arrays and a boxed `Double` in the score
map. A string pays for the `Key`, two `byte[]`s, a `StringValue`, a `HashMap`
entry and two slot-array references. Closing it would mean compact encodings
for small collections, as Redis does — the biggest single memory win available.

### RJ-51 — profiling the gap, and fixing what it found

*2026-12-01*

**How:** the server run under Java Flight Recorder (`settings=profile`) through
`redis-benchmark` SET + GET, 1M requests each, unpipelined and 16-pipelined, then
`jfr view gc-pauses / allocation-by-class / hot-methods` and the raw execution
samples grouped by caller.

**What the gap was made of:**

| Finding | Evidence |
|---|---|
| **GC** — the tail | 29 young collections in the run, median pause 4.3 ms, max 7.8 ms. Redis has no GC; this is where our p99.9 of ~4 ms came from |
| **Allocation** | 69% of bytes allocated were `byte[]`; then `String` 10%, `HashMap$Node` 6% |
| **Replication encoding with no replicas** | `Aof.encode ← ReplicationMaster.propagate`: **~15% of CPU samples**. Every write was encoded into the backlog although no replica had ever connected |
| **RESP headers built as Strings** | `String.getBytes / encodeUTF8 / Integer.toString ← RespWriter.writeBulkString`: **~12%**. Each bulk reply made `"$" + len + "\r\n"` into a String and then encoded it |
| Selector bookkeeping | `HashMap` iteration over the selected keys each pass (~4%) — inherent to NIO |

(An `ArrayList.grow` attributed to `RespDecoder.next` also showed up; the code
sizes that list from the array count, so it's most likely an inlining
artifact — noted, not chased.)

**Fixes:**
1. **The replication stream starts with the first replica**, as in Redis (its
   backlog is created when the first replica connects). Until then `propagate`
   does nothing; the first `PSYNC` gets a snapshot at offset 0.
2. **RESP headers written as bytes:** `RespWriter` fills a small reusable buffer
   with type byte + ASCII digits + CRLF; `Aof.encode` writes into an
   exactly-sized array. No String per reply.

**Effect** — `bench/bench.py throughput`, same machine, before → after:

| | before | after | Redis (same run) |
|---|---|---|---|
| GET, -P 1 | 154,799 · p99.9 4.02 ms | **181,818 · p99.9 1.80 ms** | 169,635 · 3.76 ms |
| SET, -P 1 | 173,160 · p99.9 4.12 ms | **193,611 · p99.9 0.82 ms** | 195,886 · 0.74 ms |
| GET, -P 16 | 2,222,222 | **2,325,581** | 2,380,952 |
| SET, -P 16 | 1,234,568 · p99 4.70 ms | **1,626,016 · p99 1.07 ms** | 1,226,994 · 0.91 ms |

+5–32% throughput, and the unpipelined p99.9 down from ~4 ms to 0.8–1.8 ms —
less garbage per request means fewer GC pauses. What's left of the gap:
pipelined SET still has a ~5 ms p99.9 (GC), and memory per key (RJ-50) — the
JVM's object-per-member layout vs Redis's packed encodings.

**Expiry: the 10% rule.** Phase 3 kept the design doc's 25% stop rule and
recorded that Redis 6+ uses 10%. A fair A/B on today's build (same machine,
back to back, garbage measured relative to the live set at the measured write
rate):

| | write rate | expired-but-uncollected, % of live set (median / worst) |
|---|---|---|
| 25% rule, run 1 | 165k/s | 175% / 200% |
| **10% rule, run 1** | 172k/s | **91% / 103%** |
| 25% rule, run 2 | 41k/s | 180% / 380% |
| **10% rule, run 2** | 28k/s | **61% / 146%** |
| real Redis | 13k/s | 17% / 30% |

The 10% rule roughly halves the garbage, so it's now the rule (the collector's
test tightened from < 30% to < 15% dead in its fixed scenario). The rest of the
gap is Redis's *fast* expire cycles between event-loop iterations, which we
don't have. (Run 2's rates dropped for every server alike — the machine slowed
mid-run.)

**Checked:** `mvn clean test` exit 0, 556 tests (replication tests updated: no
stream before the first replica).

---

### RJ-52 — README, and the project wrapped up

*2026-12-02*

- `README.md` rewritten: how to build and run (`java -jar`, the jar now has a
  main class), all flags, the 40 commands and what isn't built, the design
  decisions, the results tables vs real Redis, known differences, and how to
  rerun `bench/bench.py`.
- Comments trimmed across the code (387 → 149 lines in main): only the
  non-obvious reasons stay, ticket numbers and benchmark stories live here.
- **Checked:** a fresh `git clone` builds with `mvn clean package` (exit 0, 556
  tests), the jar starts and answers `redis-cli`.

## Phase 8 summary

Benchmarked side by side with real Redis by a script anyone can rerun:
throughput level with Redis (GET 182k/s unpipelined, 2.3M/s at -P 16), memory
2.5–12.8× per key (object-per-member vs packed encodings). A JFR profile found
two fixes worth +5–32% and halved the tail. Expiry moved to the 10% rule.
All eight phases done.

---

## Resume notes (paused 2026-12-01, resumed the same day)

**Done today:** phases 2 and 3 complete; RJ-37 (inline protocol); phase 4's
RJ-38 and RJ-39 Done; RJ-40 built and committed, ticket still In Progress.

**Next steps, in order:**

1. **Finish RJ-40.** Start the server, open `http://localhost:8080`, load the
   three expiry waves (script below) and watch the "Keys expired / sec" chart
   show them. Check the key browser and inspector by hand, in light and dark
   mode. Then mark RJ-40 Done and tick phase 4 in PHASES.md.
   ```
   python3 - <<'PY' | redis-cli --pipe
   import sys
   out = sys.stdout.buffer
   for wave, ttl in enumerate([b"5", b"10", b"15"]):
       for i in range(100_000):
           k = b"wave%d:%06d" % (wave, i)
           out.write(b"*4\r\n$5\r\nSETEX\r\n$%d\r\n%s\r\n$%d\r\n%s\r\n$1\r\nv\r\n" % (len(k), k, len(ttl), ttl))
   PY
   ```
   Keep the laptop awake during measurements (`caffeinate -dims` in another tab).
2. **Phase 5 — persistence** (epic RJ-5): AOF with `always` / `everysec` / `no`,
   replay on startup, rewrite, then a stop-the-world snapshot in our own simple
   format (decided: not RDB); `kill -9` loss per policy and ops/sec per policy.
3. **Phase 6 — concurrency experiment** (RJ-6): NIO single-threaded event loop
   beside virtual threads, benchmarked at 1/10/50/200/1000 connections. Fold in
   **RJ-29** (grow bulk buffers as bytes arrive) and writing big replies after
   the command finishes (the `KEYS` finding in RJ-39).
4. **Phase 7 — replication** (RJ-7), our own format, master → replica.
5. **Phase 8 — measure and write up** (RJ-8): README, results table, profile the
   gap; revisit expiry reclaim (10% stop rule and/or fast cycles — wave 1 above
   was collected at only ~300 keys/s).

Decisions already made by the user: create 2–4 tickets per phase as each starts
(no need to ask again); our own snapshot/replication format, not RDB; open items
handled at Claude's judgement (as listed above).
