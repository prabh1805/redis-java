# redis-java

A Redis server written from scratch in Java 21: no frameworks, JUnit 5 only for
tests. It speaks RESP2, so the real `redis-cli` and `redis-benchmark` work against
it unchanged. Behaviour was checked side by side against real Redis 8, down to
the exact error text.

It covers a subset of Redis, not all of it. The pieces it does have are built
the way Redis builds them: a single-threaded event loop, an append-only file
with group commit, snapshots, and master–replica replication with partial
resync. There's also a small live dashboard.

## Run it

```
mvn package
java -jar target/redis-java-1.0-SNAPSHOT.jar          # port 6379, dashboard on http://localhost:8080
redis-cli -p 6379 set hello world
```

| flag | default | |
|---|---|---|
| `--port` | 6379 | RESP port |
| `--admin-port` | 8080 | dashboard and JSON API |
| `--appendonly yes\|no` | no | turn the AOF on |
| `--appendfsync always\|everysec\|no` | everysec | fsync policy |
| `--dir` | `.` | where the AOF and snapshot go |
| `--io eventloop\|threads` | eventloop | NIO event loop, or a virtual thread per connection |
| `--replicaof host port` | | start as a replica |

Tests: `mvn clean test` (556 tests).

## Commands (40)

| group | commands |
|---|---|
| strings | `GET` `SET` `SETEX` |
| lists | `LPUSH` `RPUSH` `LPOP` `RPOP` `LRANGE` `LLEN` |
| hashes | `HSET` `HGET` `HGETALL` `HDEL` |
| sets | `SADD` `SREM` `SMEMBERS` `SISMEMBER` |
| sorted sets | `ZADD` `ZSCORE` `ZRANGE` `ZRANGEBYSCORE` `ZREM` |
| keys | `DEL` `EXISTS` `TYPE` `EXPIRE` `PEXPIREAT` `TTL` `PERSIST` `DBSIZE` `KEYS` `SCAN` |
| connection | `PING` `ECHO` |
| server | `SAVE` `BGSAVE` `BGREWRITEAOF` `REPLICAOF` `ROLE` `PSYNC` |

Not built: transactions, pub/sub, Lua, blocking commands (`BLPOP`), `AUTH`/ACLs,
`SELECT`, cluster, sentinel, RESP3, and most of Redis's ~240 commands. Options
we don't support (e.g. `EXPIRE ... NX`, `ZRANGE ... BYSCORE`) return a syntax
error rather than being silently ignored.

## How it works

```
socket ─▶ EventLoop (one thread, NIO selector)
            ├─ RespDecoder      push decoder, RESP2 + inline commands
            ├─ CommandHandler   lookup, arity, run under the keyspace lock
            │    ├─ Keyspace    slot table + TTL table, lazy + active expiry
            │    ├─ Aof         buffered append, one fsync per loop pass
            │    └─ ReplicationMaster ─▶ ReplicaFeeder (thread per replica)
            └─ RespWriter       replies, written when the socket can take them
AdminServer (JDK HttpServer) ─▶ /api/stats, /api/keys, /api/key, SSE stream, dashboard
```

Design decisions worth knowing:

- **Single-threaded event loop by default.** Commands take one global lock (like
  Redis's single thread), so extra threads add overhead without adding
  parallelism. The thread-per-connection model is still there behind
  `--io threads` for comparison, and the event loop was never slower.
- **`ReentrantLock`, not `synchronized`.** On Java 21 `synchronized` pins virtual
  threads.
- **Keyspace as a slot table.** Keys also live in arrays with swap-remove, so a
  random pick is O(1) (active expiry samples like Redis's `activeExpireCycle`) and
  SCAN walks a stable cursor that never skips a key that's present the whole time.
- **Hand-written skip list** for sorted sets, with spans like Redis's `zskiplist`,
  so rank queries are O(log n).
- **Group commit for the AOF.** `append()` only buffers under the lock. The
  client waits outside it, and whoever gets there first writes and fsyncs the
  whole batch. This took `fsync always` from 365 to ~9,000 SET/s.
- **No `fork()` in Java.** Snapshots and AOF rewrites serialize the data under
  the lock (a short stop-the-world pause), then write the file on another thread.
- **Replication with Redis's protocol shape** (`PSYNC`, `+FULLRESYNC`,
  `+CONTINUE`, replication ID + byte offset, 1 MB backlog), using our own
  checksummed snapshot format instead of RDB. TTLs are propagated as absolute
  `PEXPIREAT`, so replicas and replays expire keys at the same moment.
- **Binary safe throughout.** Keys and values are `byte[]`. Numbers parse and
  print exactly like Redis (`string2ll`, `strtod`, `d2string` ports), and glob
  matching is a line-for-line port of `stringmatchlen`.

## Results

Same machine (MacBook), against real Redis 8.10.3, `redis-benchmark` with 50
connections, 200k requests, median of 3 runs:

| test | pipeline | redis-java | Redis |
|---|---|---|---|
| GET | 1 | 181,818 ops/s · p99.9 1.80 ms | 169,635 · 3.76 ms |
| SET | 1 | 193,611 · p99.9 0.82 ms | 195,886 · 0.74 ms |
| GET | 16 | 2,325,581 | 2,380,952 |
| SET | 16 | 1,626,016 · p99 1.07 ms | 1,226,994 · 0.91 ms |

Throughput is level with Redis at this concurrency. The remaining tail latency
comes from GC pauses, which Redis doesn't have.

Memory is where the JVM loses. Redis packs small collections into one byte
array (listpack). Here every member is its own object.

| type | redis-java | Redis | ratio |
|---|---|---|---|
| string (16-byte value) | 201 B/key | 80 B | 2.5× |
| list of 10 | 759 B | 176 B | 4.3× |
| hash of 10 | 1,431 B | 208 B | 6.9× |
| set of 10 | 1,210 B | 176 B | 6.9× |
| zset of 10 | 2,654 B | 208 B | 12.8× |

Other measurements (details in [docs/WORKLOG.md](docs/WORKLOG.md)):

- **Profiling (JFR):** two fixes from one profile gave +5–32% throughput and cut
  unpipelined p99.9 from ~4 ms to under 2 ms. Replication was encoding writes
  with no replica connected (15% of CPU), and RESP headers were built through
  Strings (12% of CPU).
- **Persistence:** `fsync always` ~9,000 SET/s with group commit (Redis 7,168).
  The no-fork pause costs 128–131 ms per million keys for a snapshot and 241–250 ms
  for an AOF rewrite. Redis pays 2–5 ms.
- **Replication:** 0 of ~50,000 keys differed after 10 s of writes from 150
  clients, including after a `kill -9` of the replica mid-load. Replica lag stayed
  around 41–46 KB at 6–8 MB/s. A full resync of 1M keys took about 1.1 s.

## Reproduce the numbers

Needs JDK 21+, Maven, and `redis-server`, `redis-benchmark`, `redis-cli` on the PATH.

```
python3 bench/bench.py throughput    # ops/sec, p50 / p99 / p99.9, vs real Redis
python3 bench/bench.py memory        # bytes per key, per type
```

The script builds the project, starts both servers on spare ports (7379 and
7380), runs the benchmark and stops both. Results depend on the machine; the
table above is what it produced on mine.

## Known differences from Redis

- The protocol parser is stricter about CRLF framing than Redis is.
- Snapshot and replication formats are our own, so a replica of this server
  can't follow real Redis and vice versa.
- No fast expire cycles. Expired keys are reclaimed by lazy deletion and a
  10-times-a-second sampler only, so more dead keys linger under heavy churn.
- Memory per key is 2.5–12.8× higher (see above).

## Repo map

```
src/main/java/com/prabh/redis/
  Server, Config        startup and flags
  net/                  EventLoop (NIO), ByteReader
  protocol/             RespDecoder, RespParser, RespWriter, InlineSplitter
  command/              one class per command, grouped by type
  store/                Keyspace, value types, SkipList, ExpiryCollector
  persistence/          Aof, AofLoader, AofRewriter, Snapshot
  replication/          master, backlog, feeder, replica link
  admin/                dashboard HTTP server and JSON
  util/                 Redis-exact number parsing/formatting, glob
bench/bench.py          benchmark vs real Redis
docs/                   design, phase plan, full work log
```
