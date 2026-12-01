package com.prabh.redis.persistence;

import com.prabh.redis.command.CommandHandler;
import com.prabh.redis.command.CommandRegistry;
import com.prabh.redis.command.TestClient;
import com.prabh.redis.command.generic.DelCommand;
import com.prabh.redis.command.generic.ExpireCommand;
import com.prabh.redis.command.generic.PexpireatCommand;
import com.prabh.redis.command.generic.TtlCommand;
import com.prabh.redis.command.hash.HgetallCommand;
import com.prabh.redis.command.hash.HsetCommand;
import com.prabh.redis.command.list.LpushCommand;
import com.prabh.redis.command.list.LrangeCommand;
import com.prabh.redis.command.list.RpopCommand;
import com.prabh.redis.command.set.SaddCommand;
import com.prabh.redis.command.set.SmembersCommand;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.command.string.SetexCommand;
import com.prabh.redis.command.zset.ZaddCommand;
import com.prabh.redis.command.zset.ZrangeCommand;
import com.prabh.redis.admin.Stats;
import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AofTest {

    @TempDir
    Path dir;

    private long now = 1_764_000_000_000L;
    private Path file;
    private Aof aof;
    private Keyspace keyspace;
    private CommandHandler handler;
    private final ByteArrayOutputStream replies = new ByteArrayOutputStream();

    private static List<Command> commands() {
        return List.of(new SetCommand(), new GetCommand(), new SetexCommand(), new DelCommand(), new ExpireCommand(),
                new PexpireatCommand(), new TtlCommand(), new LpushCommand(), new RpopCommand(), new LrangeCommand(),
                new HsetCommand(), new HgetallCommand(), new SaddCommand(), new SmembersCommand(), new ZaddCommand(),
                new ZrangeCommand());
    }

    @BeforeEach
    void setUp() throws Exception {
        file = dir.resolve("appendonly.aof");
        aof = new Aof(file, Aof.Fsync.NO);
        keyspace = new Keyspace(() -> now);
        handler = new CommandHandler(new RespWriter(replies), keyspace, new CommandRegistry(commands()), new Stats(), aof);
    }

    @AfterEach
    void tearDown() throws Exception {
        aof.close();
    }

    private String run(String... args) throws IOException {
        replies.reset();
        handler.handle(Arrays.stream(args).map(a -> a.getBytes(StandardCharsets.ISO_8859_1)).toList());
        return replies.toString(StandardCharsets.ISO_8859_1);
    }

    private String log() throws IOException {
        return Files.readString(file, StandardCharsets.ISO_8859_1);
    }

    // a fresh server reading the same file
    private TestClient replayed(long at) throws IOException {
        Keyspace fresh = new Keyspace(() -> at);
        CommandHandler replay = new CommandHandler(new RespWriter(OutputStream.nullOutputStream()), fresh,
                new CommandRegistry(commands()));
        AofLoader.load(file, replay);
        return new TestClient(fresh, commands().toArray(new Command[0]));
    }

    @Test
    void writesAreLoggedAsRespAndReadsAreNot() throws Exception {
        run("SET", "k", "v");
        run("GET", "k");
        run("LPUSH", "l", "a");
        assertEquals("*3\r\n$3\r\nSET\r\n$1\r\nk\r\n$1\r\nv\r\n*3\r\n$5\r\nLPUSH\r\n$1\r\nl\r\n$1\r\na\r\n", log());
    }

    @Test
    void failedWritesAreNotLogged() throws Exception {
        run("LPUSH", "l", "a");
        int before = log().length();
        run("SET", "k", "v", "NX");            // syntax error
        run("HSET", "l", "f", "v");            // WRONGTYPE
        run("ZADD", "z", "notanumber", "m");   // bad score
        run("EXPIRE", "l", "x");               // bad seconds
        assertEquals(before, log().length());
    }

    @Test
    void expireIsLoggedAsTheAbsoluteDeadline() throws Exception {
        run("SET", "k", "v");
        run("EXPIRE", "k", "100");
        assertTrue(log().endsWith("*3\r\n$9\r\nPEXPIREAT\r\n$1\r\nk\r\n$13\r\n" + (now + 100_000) + "\r\n"), log());
    }

    @Test
    void setexIsLoggedAsSetPlusPexpireat() throws Exception {
        run("SETEX", "k", "10", "v");
        assertEquals("*3\r\n$3\r\nSET\r\n$1\r\nk\r\n$1\r\nv\r\n*3\r\n$9\r\nPEXPIREAT\r\n$1\r\nk\r\n$13\r\n" + (now + 10_000) + "\r\n", log());
    }

    @Test
    void anExpireThatDeletesIsLoggedAsDel() throws Exception {
        run("SET", "k", "v");
        run("EXPIRE", "k", "-1");
        assertTrue(log().endsWith("*2\r\n$3\r\nDEL\r\n$1\r\nk\r\n"), log());
    }

    // the point of absolute times: replaying later must not give the keys their full TTL again
    @Test
    void replayReproducesTheDataAndTtlsDontStartOver() throws Exception {
        run("SET", "s", "v");
        run("SETEX", "t", "100", "v");
        run("LPUSH", "l", "a", "b", "c");
        run("RPOP", "l");
        run("HSET", "h", "f", "v");
        run("SADD", "st", "x", "y");
        run("ZADD", "z", "1.5", "m", "2", "n");
        run("SET", "gone", "v");
        run("DEL", "gone");

        TestClient later = replayed(now + 40_000);
        assertEquals("$1\r\nv\r\n", later.send("GET", "s"));
        assertEquals(":60\r\n", later.send("TTL", "t"));
        assertEquals(TestClient.array("c", "b"), later.send("LRANGE", "l", "0", "-1"));
        assertEquals(TestClient.array("f", "v"), later.send("HGETALL", "h"));
        assertEquals(TestClient.array("x", "y"), later.send("SMEMBERS", "st"));
        assertEquals(TestClient.array("m", "1.5", "n", "2"), later.send("ZRANGE", "z", "0", "-1", "WITHSCORES"));
        assertEquals("$-1\r\n", later.send("GET", "gone"));

        TestClient muchLater = replayed(now + 200_000);
        assertEquals("$-1\r\n", muchLater.send("GET", "t"));
    }

    @Test
    void aTailCutOffMidCommandIsTruncatedAndTheRestLoads() throws Exception {
        run("SET", "a", "1");
        run("SET", "b", "2");
        long whole = Files.size(file);
        Files.write(file, "*3\r\n$3\r\nSET\r\n$1\r\nc\r\n$1".getBytes(), java.nio.file.StandardOpenOption.APPEND);

        TestClient after = replayed(now);
        assertEquals("$1\r\n1\r\n", after.send("GET", "a"));
        assertEquals("$1\r\n2\r\n", after.send("GET", "b"));
        assertEquals("$-1\r\n", after.send("GET", "c"));
        assertEquals(whole, Files.size(file));
    }

    @Test
    void aCorruptFileStopsTheLoad() throws Exception {
        Files.write(file, "*1\r\n$x\r\n".getBytes(), java.nio.file.StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> replayed(now));
    }

    @Test
    void aMissingFileLoadsNothing() throws Exception {
        assertEquals(0, AofLoader.load(dir.resolve("nope.aof"), handler));
    }

    @Test
    void binaryValuesSurviveTheLog() throws Exception {
        handler.handle(List.of("SET".getBytes(), new byte[]{(byte) 0xFF, '\r', '\n'}, new byte[]{0, 1, (byte) 0xFE}));
        Keyspace fresh = new Keyspace(() -> now);
        AofLoader.load(file, new CommandHandler(new RespWriter(OutputStream.nullOutputStream()), fresh, new CommandRegistry(commands())));
        TestClient client = new TestClient(fresh, new GetCommand());
        assertArrayEquals(new byte[]{'$', '3', '\r', '\n', 0, 1, (byte) 0xFE, '\r', '\n'},
                client.sendBytes("GET".getBytes(), new byte[]{(byte) 0xFF, '\r', '\n'}));
    }

    @Test
    void everyPolicyWritesTheSameLog() throws Exception {
        for (Aof.Fsync policy : Aof.Fsync.values()) {
            Path p = dir.resolve(policy + ".aof");
            try (Aof a = new Aof(p, policy)) {
                long position = a.append(List.of(List.of("SET".getBytes(), "k".getBytes(), "v".getBytes())));
                assertEquals(0, Files.size(p), "append only buffers");
                a.waitFor(position);
                // written to the OS once waited for, whatever the policy
                assertEquals("*3\r\n$3\r\nSET\r\n$1\r\nk\r\n$1\r\nv\r\n", Files.readString(p));
            }
        }
    }

    @Test
    void appendReturnsTheExactByteLengthOfTheLog() throws Exception {
        List<byte[]> cmd = List.of("SET".getBytes(), new byte[300], "v".getBytes());
        long position = aof.append(List.of(cmd, cmd));
        aof.waitFor(position);
        assertEquals(position, Files.size(file));
        assertEquals(Aof.encode(cmd).length, Aof.encodedLength(cmd));
    }

    // group commit: many clients at once, every acknowledged write in the file exactly once, in a
    // file that replays cleanly
    @Test
    void concurrentClientsWithFsyncAlwaysAllEndUpInTheLog() throws Exception {
        aof.close();
        Path shared = dir.resolve("shared.aof");
        Keyspace ks = new Keyspace();
        try (Aof always = new Aof(shared, Aof.Fsync.ALWAYS)) {
            List<Thread> threads = new java.util.ArrayList<>();
            for (int c = 0; c < 16; c++) {
                int client = c;
                CommandHandler h = new CommandHandler(new RespWriter(OutputStream.nullOutputStream()), ks,
                        new CommandRegistry(commands()), new Stats(), always);
                threads.add(Thread.ofVirtual().start(() -> {
                    try {
                        for (int i = 0; i < 50; i++) {
                            h.handle(List.of("SET".getBytes(), ("k" + client + ":" + i).getBytes(), "v".getBytes()));
                        }
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                }));
            }
            for (Thread t : threads) {
                t.join();
            }
        }
        Keyspace fresh = new Keyspace();
        long replayedCommands = AofLoader.load(shared, new CommandHandler(new RespWriter(OutputStream.nullOutputStream()),
                fresh, new CommandRegistry(commands())));
        assertEquals(800, replayedCommands);
        assertEquals(800, fresh.size());
        aof = new Aof(file, Aof.Fsync.NO);
    }
}
