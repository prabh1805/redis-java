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
- Test suite: 126 JUnit 5 tests, no sockets, all green (as of RJ-21).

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
