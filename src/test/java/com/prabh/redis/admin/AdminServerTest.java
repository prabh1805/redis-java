package com.prabh.redis.admin;

import com.prabh.redis.command.CommandHandler;
import com.prabh.redis.command.CommandRegistry;
import com.prabh.redis.command.generic.ExpireCommand;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.hash.HsetCommand;
import com.prabh.redis.command.list.RpushCommand;
import com.prabh.redis.command.set.SaddCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.command.zset.ZaddCommand;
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
                new CommandRegistry(List.of(new SetCommand(), new GetCommand(), new ExpireCommand(), new RpushCommand(),
                        new HsetCommand(), new SaddCommand(), new ZaddCommand())), stats);
    }

    @AfterEach
    void tearDown() {
        admin.stop();
    }

    private void run(String... args) throws Exception {
        handler.handle(java.util.Arrays.stream(args).map(String::getBytes).toList());
    }

    private void runBytes(byte[]... args) throws Exception {
        handler.handle(List.of(args));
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

    // ---- /api/keys ----

    @Test
    void keysPagesThroughEverythingWithTypeAndTtl() throws Exception {
        for (int i = 0; i < 250; i++) {
            run("SET", "user:" + i, "v");
        }
        run("RPUSH", "queue", "a");
        run("EXPIRE", "queue", "100");

        java.util.Set<String> seen = new java.util.HashSet<>();
        String cursor = "0";
        int calls = 0;
        do {
            String body = get("/api/keys?count=40&cursor=" + cursor).body();
            cursor = body.replaceAll("^\\{\"cursor\":\"(\\d+)\".*", "$1");
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"key\":\"([^\"]+)\"").matcher(body);
            while (m.find()) {
                seen.add(m.group(1));
            }
            calls++;
        } while (!cursor.equals("0"));
        assertEquals(251, seen.size());
        assertEquals(7, calls);
        assertTrue(get("/api/keys?pattern=queue").body().contains("{\"key\":\"queue\",\"type\":\"list\",\"ttl\":100}"));
    }

    @Test
    void keysFiltersByPatternAndType() throws Exception {
        run("SET", "user:1", "v");
        run("SET", "user:2", "v");
        run("SET", "order:1", "v");
        run("SADD", "user:set", "a");
        String body = get("/api/keys?pattern=user%3A*&type=string&count=1000").body();
        assertTrue(body.startsWith("{\"cursor\":\"0\",\"keys\":["), body);
        assertTrue(body.contains("user:1") && body.contains("user:2"), body);
        assertFalse(body.contains("order:1") || body.contains("user:set"), body);
    }

    @Test
    void keysRejectsBadParameters() throws Exception {
        assertEquals(400, get("/api/keys?cursor=x").statusCode());
        assertEquals(400, get("/api/keys?count=0").statusCode());
    }

    // ---- /api/key ----

    @Test
    void keyRendersEachType() throws Exception {
        run("SET", "s", "hello");
        run("RPUSH", "l", "a", "b");
        run("HSET", "h", "f", "v");
        run("SADD", "st", "x");
        run("ZADD", "z", "1.5", "m");
        assertEquals("{\"key\":\"s\",\"type\":\"string\",\"ttl\":-1,\"length\":5,\"value\":\"hello\",\"truncated\":false}",
                get("/api/key?key=s").body());
        assertEquals("{\"key\":\"l\",\"type\":\"list\",\"ttl\":-1,\"length\":2,\"value\":[\"a\",\"b\"],\"truncated\":false}",
                get("/api/key?key=l").body());
        assertEquals("{\"key\":\"h\",\"type\":\"hash\",\"ttl\":-1,\"length\":1,\"value\":[[\"f\",\"v\"]],\"truncated\":false}",
                get("/api/key?key=h").body());
        assertEquals("{\"key\":\"st\",\"type\":\"set\",\"ttl\":-1,\"length\":1,\"value\":[\"x\"],\"truncated\":false}",
                get("/api/key?key=st").body());
        assertEquals("{\"key\":\"z\",\"type\":\"zset\",\"ttl\":-1,\"length\":1,\"value\":[[\"m\",\"1.5\"]],\"truncated\":false}",
                get("/api/key?key=z").body());
    }

    @Test
    void bigValuesAreCappedAndSaySo() throws Exception {
        String[] push = new String[502];
        push[0] = "RPUSH";
        push[1] = "big";
        for (int i = 0; i < 500; i++) {
            push[i + 2] = "item" + i;
        }
        run(push);
        run("SET", "long", "x".repeat(10_000));
        String list = get("/api/key?key=big").body();
        assertTrue(list.contains("\"length\":500") && list.contains("\"item99\"") && !list.contains("\"item100\""), list);
        assertTrue(list.endsWith("\"truncated\":true}"));
        String string = get("/api/key?key=long").body();
        assertTrue(string.contains("\"length\":10000") && string.contains("x".repeat(4096) + "\"") && !string.contains("x".repeat(4097)));
        assertTrue(string.endsWith("\"truncated\":true}"));
    }

    @Test
    void binaryKeysAndValuesSurviveTheRoundTrip() throws Exception {
        runBytes("SET".getBytes(), new byte[]{(byte) 0xFF, 'k'}, new byte[]{0x00, (byte) 0xFE});
        assertEquals("{\"key\":{\"base64\":\"/2s=\"},\"type\":\"string\",\"ttl\":-1,\"length\":2,\"value\":{\"base64\":\"AP4=\"},\"truncated\":false}",
                get("/api/key?key=%FFk").body());
    }

    @Test
    void missingKeyIs404AndMissingParameterIs400() throws Exception {
        assertEquals(404, get("/api/key?key=nope").statusCode());
        assertEquals(400, get("/api/key").statusCode());
    }

    // ---- /api/stream and the page ----

    @Test
    void streamSendsTheHistoryThenEachNewSnapshot() throws Exception {
        admin.takeSnapshot();
        run("SET", "a", "1");
        try (java.net.Socket socket = new java.net.Socket("localhost", admin.port())) {
            socket.getOutputStream().write("GET /api/stream HTTP/1.1\r\nHost: x\r\n\r\n".getBytes());
            java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream()));
            socket.setSoTimeout(5000);
            assertEquals("HTTP/1.1 200 OK", in.readLine());
            String line;
            boolean eventStream = false;
            while (!(line = in.readLine()).isEmpty()) {
                eventStream |= line.equalsIgnoreCase("Content-Type: text/event-stream; charset=utf-8");
            }
            assertTrue(eventStream);
            // the history comes first (the background sampler may have added to it too), then the
            // snapshot taken after the SET, which is the first one to see the key
            java.util.List<String> events = new java.util.ArrayList<>();
            admin.takeSnapshot();
            while (events.isEmpty() || !events.get(events.size() - 1).contains("\"keys\":1")) {
                line = in.readLine();
                if (line.startsWith("data: ")) {
                    events.add(line.substring(6));
                }
                assertTrue(events.size() < 10, events.toString());
            }
            assertTrue(events.get(0).startsWith("{\"time\":"), events.get(0));
            assertTrue(events.get(0).contains("\"keys\":0"), "history from before the SET comes first");
        }
    }

    @Test
    void historyKeepsTheLastTwoMinutes() {
        for (int i = 0; i < AdminServer.HISTORY + 30; i++) {
            admin.takeSnapshot();
        }
        // nothing to assert from outside except that a stream still opens fine; the cap itself is
        // checked through the backlog size
        assertTrue(admin.historySize() <= AdminServer.HISTORY);
    }

    @Test
    void servesTheDashboardPage() throws Exception {
        HttpResponse<String> page = get("/");
        assertEquals(200, page.statusCode());
        assertTrue(page.headers().firstValue("Content-Type").orElseThrow().startsWith("text/html"));
        assertTrue(page.body().contains("<title>redis-java dashboard</title>"));
        assertTrue(page.body().contains("new EventSource('/api/stream')"));
        assertEquals(404, get("/nope").statusCode());
    }
}
