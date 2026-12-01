package com.prabh.redis.admin;

import com.prabh.redis.command.CommandHandler;
import com.prabh.redis.command.CommandRegistry;
import com.prabh.redis.command.generic.ExpireCommand;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

// real HTTP on a free port - the one place the tests use a socket, because the HTTP layer is the thing under test
class AdminServerTest {

    private long now = 1_764_000_000_000L;
    private Keyspace keyspace;
    private Stats stats;
    private AdminServer admin;
    private CommandHandler handler;
    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void setUp() throws Exception {
        keyspace = new Keyspace(() -> now);
        stats = new Stats();
        admin = new AdminServer(0, keyspace, stats);
        admin.start();
        handler = new CommandHandler(new RespWriter(new ByteArrayOutputStream()), keyspace,
                new CommandRegistry(List.of(new SetCommand(), new GetCommand(), new ExpireCommand())), stats);
    }

    @AfterEach
    void tearDown() {
        admin.stop();
    }

    private void run(String... args) throws Exception {
        handler.handle(java.util.Arrays.stream(args).map(String::getBytes).toList());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + admin.port() + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void statsReflectWhatCommandsDid() throws Exception {
        run("SET", "a", "1");
        run("SET", "b", "2");
        run("EXPIRE", "b", "1");
        run("GET", "a");
        stats.clientConnected();

        HttpResponse<String> response = get("/api/stats");

        assertEquals(200, response.statusCode());
        assertEquals("application/json; charset=utf-8", response.headers().firstValue("Content-Type").orElseThrow());
        String json = response.body();
        assertTrue(json.contains("\"commandsProcessed\":4"), json);
        assertTrue(json.contains("\"connectedClients\":1"), json);
        assertTrue(json.contains("\"keys\":2"), json);
        assertTrue(json.contains("\"keysWithTtl\":1"), json);
        assertTrue(json.contains("\"expiredKeys\":0"), json);
        assertTrue(json.matches("\\{.*\"heapUsedBytes\":\\d+.*}"), json);
    }

    @Test
    void expiredKeysCountsLazyExpiry() throws Exception {
        run("SET", "b", "2");
        run("EXPIRE", "b", "1");
        now += 1001;
        run("GET", "b");
        String json = get("/api/stats").body();
        assertTrue(json.contains("\"expiredKeys\":1"), json);
        assertTrue(json.contains("\"keys\":0"), json);
    }
}
