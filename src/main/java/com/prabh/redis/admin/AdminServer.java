package com.prabh.redis.admin;

import com.prabh.redis.store.Keyspace;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

// read-only HTTP window onto the server. writes go through RESP, where they belong.
// rule for everything in here: never do work proportional to the size of the keyspace
public class AdminServer {
    private final HttpServer http;
    private final Keyspace keyspace;
    private final Stats stats;

    public AdminServer(int port, Keyspace keyspace, Stats stats) throws IOException {
        this.keyspace = keyspace;
        this.stats = stats;
        this.http = HttpServer.create(new InetSocketAddress(port), 0);
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        http.createContext("/api/stats", this::stats);
    }

    public void start() {
        http.start();
    }

    public void stop() {
        http.stop(0);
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
        return "{\"uptimeSeconds\":" + stats.uptimeSeconds()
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
