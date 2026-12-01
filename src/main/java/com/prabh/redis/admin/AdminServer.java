package com.prabh.redis.admin;

import com.prabh.redis.store.HashValue;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.ListValue;
import com.prabh.redis.store.ScoredMember;
import com.prabh.redis.store.SetValue;
import com.prabh.redis.store.StringValue;
import com.prabh.redis.store.Value;
import com.prabh.redis.store.ZSetValue;
import com.prabh.redis.util.Glob;
import com.prabh.redis.util.Numbers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

// read-only HTTP window onto the server. writes go through RESP, where they belong.
// rule for everything in here: never do work proportional to the size of the keyspace
public class AdminServer {
    // how much of a key the inspector shows. enough to see what it is, never enough to stall anyone
    static final int MAX_ITEMS = 100;
    static final int MAX_STRING_BYTES = 4096;
    static final int MAX_SCAN_COUNT = 1000;
    // two minutes of once-a-second snapshots, so a freshly opened page has a history to draw
    static final int HISTORY = 120;

    private final HttpServer http;
    private final Keyspace keyspace;
    private final Stats stats;

    // the last HISTORY snapshots and a running count of how many there have ever been, so each
    // stream knows which ones it hasn't sent yet. guarded by historyLock - a lock and condition, not
    // synchronized/wait, because every open page parks a virtual thread here (same reason as Keyspace)
    private final ArrayDeque<String> history = new ArrayDeque<>();
    private long snapshotsTaken;
    private final ReentrantLock historyLock = new ReentrantLock();
    private final Condition newSnapshot = historyLock.newCondition();
    private final ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor(
            runnable -> Thread.ofPlatform().daemon().name("admin-sampler").unstarted(runnable));

    public AdminServer(int port, Keyspace keyspace, Stats stats) throws IOException {
        this.keyspace = keyspace;
        this.stats = stats;
        this.http = HttpServer.create(new InetSocketAddress(port), 0);
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        http.createContext("/api/stats", this::stats);
        http.createContext("/api/keys", this::keys);
        http.createContext("/api/key", this::key);
        http.createContext("/api/stream", this::stream);
        http.createContext("/", this::page);
    }

    public void start() {
        sampler.scheduleAtFixedRate(this::takeSnapshot, 0, 1, TimeUnit.SECONDS);
        http.start();
    }

    public void stop() {
        sampler.shutdownNow();
        http.stop(0);
    }

    int historySize() {
        historyLock.lock();
        try {
            return history.size();
        } finally {
            historyLock.unlock();
        }
    }

    void takeSnapshot() {
        String json = statsJson();
        historyLock.lock();
        try {
            history.addLast(json);
            if (history.size() > HISTORY) {
                history.removeFirst();
            }
            snapshotsTaken++;
            newSnapshot.signalAll();
        } finally {
            historyLock.unlock();
        }
    }

    // GET /api/stream - server-sent events: the history first, then one snapshot a second until the
    // browser goes away. each stream is its own virtual thread, parked between snapshots
    private void stream(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, 0);
        long sent;
        String[] backlog;
        historyLock.lock();
        try {
            backlog = history.toArray(new String[0]);
            sent = snapshotsTaken;
        } finally {
            historyLock.unlock();
        }
        try (OutputStream out = exchange.getResponseBody()) {
            for (String json : backlog) {
                out.write(("data: " + json + "\n\n").getBytes(StandardCharsets.UTF_8));
            }
            out.flush();
            while (true) {
                String json;
                historyLock.lock();
                try {
                    while (snapshotsTaken == sent) {
                        newSnapshot.await();
                    }
                    sent = snapshotsTaken;
                    json = history.peekLast();
                } finally {
                    historyLock.unlock();
                }
                out.write(("data: " + json + "\n\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (IOException | InterruptedException e) {
            // the page was closed - that's the normal way a stream ends
        }
    }

    // GET / - the dashboard, one static file from the classpath
    private void page(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestURI().getPath().equals("/")) {
            sendJson(exchange, 404, "{\"error\":\"not found\"}");
            return;
        }
        byte[] body;
        try (InputStream in = AdminServer.class.getResourceAsStream("/dashboard/index.html")) {
            body = in.readAllBytes();
        }
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    public int port() {
        return http.getAddress().getPort();
    }

    String statsJson() {
        int keys;
        int keysWithTtl;
        // O(1) reads, but they're plain fields guarded by the lock, so take it for a moment
        keyspace.lock().lock();
        try {
            keys = keyspace.size();
            keysWithTtl = keyspace.keysWithTtl();
        } finally {
            keyspace.lock().unlock();
        }
        Runtime rt = Runtime.getRuntime();
        return "{\"time\":" + System.currentTimeMillis()
                + ",\"uptimeSeconds\":" + stats.uptimeSeconds()
                + ",\"connectedClients\":" + stats.connectedClients()
                + ",\"commandsProcessed\":" + stats.commandsProcessed()
                + ",\"opsPerSec\":" + stats.opsPerSec()
                + ",\"keys\":" + keys
                + ",\"keysWithTtl\":" + keysWithTtl
                + ",\"expiredKeys\":" + keyspace.expiredKeys()
                + ",\"heapUsedBytes\":" + (rt.totalMemory() - rt.freeMemory())
                + ",\"heapMaxBytes\":" + rt.maxMemory()
                + "}";
    }

    // one row of the key browser
    private record KeyRow(byte[] key, String type, long ttl) {
    }

    // GET /api/keys?pattern=&cursor=&count=&type= - one SCAN step. the lock is held for `count`
    // slots at most, and the JSON is built after it's released
    private void keys(HttpExchange exchange) throws IOException {
        Map<String, byte[]> q = Query.parse(exchange.getRequestURI().getRawQuery());
        byte[] pattern = q.getOrDefault("pattern", new byte[]{'*'});
        Long cursor = q.containsKey("cursor") ? Numbers.parseLong(q.get("cursor")) : Long.valueOf(0);
        Long count = q.containsKey("count") ? Numbers.parseLong(q.get("count")) : Long.valueOf(100);
        String type = q.containsKey("type") && q.get("type").length > 0
                ? new String(q.get("type"), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT) : null;
        if (cursor == null || cursor < 0 || count == null || count < 1) {
            sendJson(exchange, 400, "{\"error\":\"cursor and count must be non-negative integers, count at least 1\"}");
            return;
        }
        List<KeyRow> rows = new ArrayList<>();
        long next;
        keyspace.lock().lock();
        try {
            next = keyspace.scan(cursor, (int) Math.min(count, MAX_SCAN_COUNT), (key, value) -> {
                String keyType = typeName(value);
                if ((Glob.matchesAll(pattern) || Glob.matches(pattern, key.bytes()))
                        && (type == null || type.equals(keyType))) {
                    rows.add(new KeyRow(key.bytes(), keyType, ttlSeconds(key)));
                }
            });
        } finally {
            keyspace.lock().unlock();
        }
        StringBuilder json = new StringBuilder("{\"cursor\":\"").append(next).append("\",\"keys\":[");
        for (int i = 0; i < rows.size(); i++) {
            KeyRow row = rows.get(i);
            json.append(i == 0 ? "" : ",").append("{\"key\":").append(Json.bytes(row.key()))
                    .append(",\"type\":\"").append(row.type()).append("\",\"ttl\":").append(row.ttl()).append('}');
        }
        sendJson(exchange, 200, json.append("]}").toString());
    }

    // GET /api/key?key= - the value, by type, capped at MAX_ITEMS / MAX_STRING_BYTES.
    // under the lock only references are collected (values are never mutated in place byte-wise);
    // encoding happens after
    private void key(HttpExchange exchange) throws IOException {
        Map<String, byte[]> q = Query.parse(exchange.getRequestURI().getRawQuery());
        byte[] name = q.get("key");
        if (name == null) {
            sendJson(exchange, 400, "{\"error\":\"missing key parameter\"}");
            return;
        }
        Key key = new Key(name);
        String type = null;
        long ttl = 0;
        long length = 0;
        List<byte[]> items = List.of();
        List<ScoredMember> scored = List.of();
        keyspace.lock().lock();
        try {
            Value value = keyspace.get(key);
            // nothing gets written to the client while the lock is held - not even a 404
            if (value != null) {
                type = typeName(value);
                ttl = ttlSeconds(key);
                switch (value) {
                    case StringValue s -> {
                        length = s.bytes().length;
                        items = List.of(s.bytes());
                    }
                    case ListValue l -> {
                        length = l.size();
                        items = l.range(0, MAX_ITEMS - 1);
                    }
                    case HashValue h -> {
                        length = h.size();
                        items = h.fieldsAndValues(MAX_ITEMS);
                    }
                    case SetValue s -> {
                        length = s.size();
                        items = s.members(MAX_ITEMS);
                    }
                    case ZSetValue z -> {
                        length = z.size();
                        items = List.of();
                        scored = z.range(0, MAX_ITEMS - 1);
                    }
                    default -> throw new IllegalStateException("unknown value " + value);
                }
            }
        } finally {
            keyspace.lock().unlock();
        }
        if (type == null) {
            sendJson(exchange, 404, "{\"error\":\"no such key\"}");
            return;
        }

        StringBuilder json = new StringBuilder("{\"key\":").append(Json.bytes(name))
                .append(",\"type\":\"").append(type).append("\",\"ttl\":").append(ttl)
                .append(",\"length\":").append(length).append(",\"value\":");
        boolean truncated;
        switch (type) {
            case "string" -> {
                byte[] bytes = items.get(0);
                truncated = bytes.length > MAX_STRING_BYTES;
                json.append(Json.bytes(truncated ? Arrays.copyOf(bytes, MAX_STRING_BYTES) : bytes));
            }
            case "hash" -> {
                truncated = length > MAX_ITEMS;
                json.append('[');
                for (int i = 0; i < items.size(); i += 2) {
                    json.append(i == 0 ? "" : ",").append('[').append(Json.bytes(items.get(i))).append(',')
                            .append(Json.bytes(items.get(i + 1))).append(']');
                }
                json.append(']');
            }
            case "zset" -> {
                truncated = length > MAX_ITEMS;
                json.append('[');
                for (int i = 0; i < scored.size(); i++) {
                    json.append(i == 0 ? "" : ",").append('[').append(Json.bytes(scored.get(i).member())).append(',')
                            .append(Json.string(Numbers.formatScore(scored.get(i).score()))).append(']');
                }
                json.append(']');
            }
            default -> {
                truncated = length > MAX_ITEMS;
                json.append('[');
                for (int i = 0; i < items.size(); i++) {
                    json.append(i == 0 ? "" : ",").append(Json.bytes(items.get(i)));
                }
                json.append(']');
            }
        }
        sendJson(exchange, 200, json.append(",\"truncated\":").append(truncated).append('}').toString());
    }

    private static String typeName(Value value) {
        return value.type().name().toLowerCase(Locale.ROOT);
    }

    // same numbers TTL gives: seconds rounded, -1 for none. caller holds the lock
    private long ttlSeconds(Key key) {
        Long deadline = keyspace.expiry(key);
        if (deadline == null) {
            return -1;
        }
        return (Math.max(deadline - keyspace.now(), 0) + 500) / 1000;
    }

    private void stats(HttpExchange exchange) throws IOException {
        sendJson(exchange, 200, statsJson());
    }

    static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }
}
