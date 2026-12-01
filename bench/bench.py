#!/usr/bin/env python3
"""Reproduce the results table: this server vs real Redis, same machine.

    python3 bench/bench.py throughput     # GET/SET ops/sec, p50 / p99 / p99.9
    python3 bench/bench.py memory         # bytes per key, per type

Needs: JDK 21+, Maven, redis-server, redis-benchmark, redis-cli on the PATH.
Builds the project, starts both servers on spare ports (ours 7379, Redis 7380),
and stops them afterwards. Nothing but the standard library.
"""
import json, os, re, shutil, socket, statistics, subprocess, sys, tempfile, time, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OURS, REDIS, ADMIN = 7379, 7380, 7381


def wait_for(port):
    for _ in range(100):
        try:
            socket.create_connection(("127.0.0.1", port), timeout=0.2).close()
            return
        except OSError:
            time.sleep(0.1)
    sys.exit(f"nothing listening on {port}")


def start_servers(workdir):
    subprocess.run(["mvn", "-q", "-DskipTests", "compile"], cwd=ROOT, check=True)
    ours = subprocess.Popen(["java", "-cp", os.path.join(ROOT, "target", "classes"), "com.prabh.redis.Server",
                             "--port", str(OURS), "--admin-port", str(ADMIN), "--dir", workdir],
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    redis = subprocess.Popen(["redis-server", "--port", str(REDIS), "--save", "", "--appendonly", "no",
                              "--dir", workdir], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    wait_for(OURS)
    wait_for(REDIS)
    return ours, redis


def benchmark(port, test, clients, pipeline, requests):
    """One redis-benchmark run: (ops/sec, p50, p99, p99.9) in ms, read from its percentile table."""
    out = subprocess.run(["redis-benchmark", "-p", str(port), "-t", test, "-n", str(requests), "-c", str(clients),
                          "-P", str(pipeline), "-r", "100000"], capture_output=True, text=True).stdout
    out = out.replace("\r", "\n")
    ops = float(re.search(r"throughput summary: ([\d.]+) requests per second", out).group(1))
    dist = [(float(p), float(ms)) for p, ms in re.findall(r"([\d.]+)% <= ([\d.]+) milliseconds", out)]
    def pct(target):
        return next(ms for p, ms in dist if p >= target)
    return ops, pct(50), pct(99), pct(99.9)


def throughput():
    workdir = tempfile.mkdtemp()
    ours, redis = start_servers(workdir)
    try:
        print("| test | pipeline | server | ops/sec | p50 ms | p99 ms | p99.9 ms |")
        print("|---|---|---|---|---|---|---|")
        for test in ("get", "set"):
            for pipeline in (1, 16):
                for name, port in (("this server", OURS), ("Redis", REDIS)):
                    runs = [benchmark(port, test, 50, pipeline, 200_000) for _ in range(3)]
                    med = lambda i: statistics.median(r[i] for r in runs)
                    print(f"| {test.upper()} | {pipeline} | {name} | {med(0):,.0f} | {med(1):.3f} | {med(2):.3f} | {med(3):.3f} |",
                          flush=True)
        print("\n50 connections, 200k requests per run, median of 3 runs, keys drawn from 100k.")
    finally:
        ours.kill()
        redis.kill()
        shutil.rmtree(workdir, ignore_errors=True)


def pipe(port, payload):
    subprocess.run(["redis-cli", "-p", str(port), "--pipe"], input=payload, stdout=subprocess.DEVNULL, check=True)


def command(*args):
    return b"*%d\r\n" % len(args) + b"".join(b"$%d\r\n%s\r\n" % (len(a), a) for a in args)


def loaders(n):
    """What gets loaded per type: n keys, collections of 10 small members each."""
    members = [b"member-%02d" % i for i in range(10)]
    return {
        "string (16-byte value)": lambda: b"".join(command(b"SET", b"key:%09d" % i, b"v" * 16) for i in range(n)),
        "list of 10": lambda: b"".join(command(b"RPUSH", b"key:%09d" % i, *members) for i in range(n)),
        "hash of 10": lambda: b"".join(command(b"HSET", b"key:%09d" % i, *[x for m in members for x in (m, b"v")]) for i in range(n)),
        "set of 10": lambda: b"".join(command(b"SADD", b"key:%09d" % i, *members) for i in range(n)),
        "zset of 10": lambda: b"".join(command(b"ZADD", b"key:%09d" % i, *[x for j, m in enumerate(members) for x in (b"%d" % j, m)]) for i in range(n)),
    }


def our_heap(pid):
    # heap after a full GC, so it counts what's live, not garbage waiting to be collected
    subprocess.run(["jcmd", str(pid), "GC.run"], stdout=subprocess.DEVNULL, check=True)
    time.sleep(0.5)
    return json.load(urllib.request.urlopen(f"http://127.0.0.1:{ADMIN}/api/stats"))["heapUsedBytes"]


def redis_used():
    info = subprocess.run(["redis-cli", "-p", str(REDIS), "info", "memory"], capture_output=True, text=True).stdout
    return int(re.search(r"used_memory:(\d+)", info).group(1))


def memory():
    n = 200_000
    print("| type | this server, bytes/key | Redis, bytes/key | ratio |")
    print("|---|---|---|---|")
    for name, payload in loaders(n).items():
        workdir = tempfile.mkdtemp()
        ours, redis = start_servers(workdir)
        try:
            data = payload()
            base_ours, base_redis = our_heap(ours.pid), redis_used()
            pipe(OURS, data)
            pipe(REDIS, data)
            per_ours = (our_heap(ours.pid) - base_ours) / n
            per_redis = (redis_used() - base_redis) / n
            print(f"| {name} | {per_ours:,.0f} | {per_redis:,.0f} | {per_ours / per_redis:.1f}x |", flush=True)
        finally:
            ours.kill()
            redis.kill()
            shutil.rmtree(workdir, ignore_errors=True)
    print(f"\n{n:,} keys per type; ours = live heap after a full GC, Redis = used_memory.")


if __name__ == "__main__":
    {"throughput": throughput, "memory": memory}.get(sys.argv[1] if len(sys.argv) > 1 else "", lambda: sys.exit(__doc__))()
