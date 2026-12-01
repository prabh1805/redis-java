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
  built in memory — 0 lost writes and ~143k LPUSH/s afterwards. A regression test
  reproduces the loss when the lock is removed.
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
- Test suite: 246 JUnit 5 tests, all green (as of RJ-24).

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

**Checked:** 246 tests green (`SetValueTest` pins each ordering case above,
plus the 512 cut-over and 64-bit bounds); 48-command `redis-cli` session
identical to real Redis; 7 raw-socket cases with binary members byte-identical.
