package com.prabh.redis.persistence;

import com.prabh.redis.admin.Stats;
import com.prabh.redis.command.Command;
import com.prabh.redis.command.CommandHandler;
import com.prabh.redis.command.CommandRegistry;
import com.prabh.redis.command.TestClient;
import com.prabh.redis.command.generic.DbsizeCommand;
import com.prabh.redis.command.generic.DelCommand;
import com.prabh.redis.command.generic.ExpireCommand;
import com.prabh.redis.command.generic.PexpireatCommand;
import com.prabh.redis.command.generic.TtlCommand;
import com.prabh.redis.command.hash.HgetallCommand;
import com.prabh.redis.command.hash.HsetCommand;
import com.prabh.redis.command.list.LrangeCommand;
import com.prabh.redis.command.list.RpushCommand;
import com.prabh.redis.command.set.SaddCommand;
import com.prabh.redis.command.set.SmembersCommand;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.command.zset.ZaddCommand;
import com.prabh.redis.command.zset.ZrangeCommand;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AofRewriterTest {

    @TempDir
    Path dir;

    private long now = 1_764_000_000_000L;
    private Path file;
    private Aof aof;
    private Keyspace keyspace;
    private CommandHandler handler;
    private AofRewriter rewriter;

    private static List<Command> commands() {
        return List.of(new SetCommand(), new GetCommand(), new DelCommand(), new ExpireCommand(), new PexpireatCommand(),
                new TtlCommand(), new RpushCommand(), new LrangeCommand(), new HsetCommand(), new HgetallCommand(),
                new SaddCommand(), new SmembersCommand(), new ZaddCommand(), new ZrangeCommand(), new DbsizeCommand());
    }

    @BeforeEach
    void setUp() throws IOException {
        file = dir.resolve("appendonly.aof");
        aof = new Aof(file, Aof.Fsync.NO);
        keyspace = new Keyspace(() -> now);
        handler = new CommandHandler(new RespWriter(OutputStream.nullOutputStream()), keyspace,
                new CommandRegistry(commands()), new Stats(), aof);
        rewriter = new AofRewriter(keyspace, aof, file);
    }

    @AfterEach
    void tearDown() throws IOException {
        aof.close();
    }

    private void run(String... args) throws IOException {
        handler.handle(Arrays.stream(args).map(a -> a.getBytes(StandardCharsets.ISO_8859_1)).toList());
    }

    private TestClient replayed() throws IOException {
        Keyspace fresh = new Keyspace(() -> now);
        AofLoader.load(file, new CommandHandler(new RespWriter(OutputStream.nullOutputStream()), fresh,
                new CommandRegistry(commands())));
        return new TestClient(fresh, commands().toArray(new Command[0]));
    }

    @Test
    void aRewrittenFileRebuildsEveryTypeAndTtl() throws Exception {
        run("SET", "s", "v");
        run("RPUSH", "l", "a", "b");
        run("HSET", "h", "f", "v", "g", "w");
        run("SADD", "st", "3", "1", "2");
        run("ZADD", "z", "1.5", "m", "-inf", "low");
        run("EXPIRE", "s", "100");

        rewriter.complete(rewriter.freeze());

        TestClient after = replayed();
        assertEquals("$1\r\nv\r\n", after.send("GET", "s"));
        assertEquals(":100\r\n", after.send("TTL", "s"));
        assertEquals(TestClient.array("a", "b"), after.send("LRANGE", "l", "0", "-1"));
        assertEquals(TestClient.array("f", "v", "g", "w"), after.send("HGETALL", "h"));
        assertEquals(TestClient.array("1", "2", "3"), after.send("SMEMBERS", "st"));
        assertEquals(TestClient.array("low", "-inf", "m", "1.5"), after.send("ZRANGE", "z", "0", "-1", "WITHSCORES"));
    }

    @Test
    void historyCollapsesToTheCurrentValues() throws Exception {
        for (int i = 0; i < 500; i++) {
            run("SET", "k", "value-" + i);
        }
        run("SET", "gone", "x");
        run("DEL", "gone");
        long before = Files.size(file);

        rewriter.complete(rewriter.freeze());

        assertEquals("*3\r\n$3\r\nSET\r\n$1\r\nk\r\n$9\r\nvalue-499\r\n", Files.readString(file));
        assertTrue(Files.size(file) * 100 < before, before + " -> " + Files.size(file));
    }

    @Test
    void bigCollectionsAreRebuilt64ItemsPerCommand() throws Exception {
        String[] push = new String[2 + 200];
        push[0] = "RPUSH";
        push[1] = "l";
        for (int i = 0; i < 200; i++) {
            push[i + 2] = "i" + i;
        }
        run(push);
        rewriter.complete(rewriter.freeze());
        String log = Files.readString(file);
        assertEquals(4, log.split("RPUSH", -1).length - 1);
        assertTrue(log.startsWith("*66\r\n"));
        assertTrue(replayed().send("LRANGE", "l", "0", "-1").startsWith("*200\r\n"));
    }

    // the hard part: clients keep writing between the freeze and the swap, and after it
    @Test
    void writesDuringAndAfterTheRewriteAreKept() throws Exception {
        run("SET", "before", "1");
        run("RPUSH", "l", "a");

        byte[] frozen = rewriter.freeze();
        run("SET", "during", "2");
        run("RPUSH", "l", "b");
        run("DEL", "before");
        rewriter.complete(frozen);
        run("SET", "after", "3");
        run("RPUSH", "l", "c");

        TestClient after = replayed();
        assertEquals("$-1\r\n", after.send("GET", "before"));
        assertEquals("$1\r\n2\r\n", after.send("GET", "during"));
        assertEquals("$1\r\n3\r\n", after.send("GET", "after"));
        assertEquals(TestClient.array("a", "b", "c"), after.send("LRANGE", "l", "0", "-1"));
        assertEquals(":3\r\n", after.send("DBSIZE"));
    }

    @Test
    void expiredKeysAreLeftOut() throws Exception {
        run("SET", "k", "v");
        run("EXPIRE", "k", "1");
        run("SET", "stays", "v");
        now += 2000;
        rewriter.complete(rewriter.freeze());
        assertFalse(Files.readString(file).contains("$1\r\nk\r\n"));
        assertEquals(":1\r\n", replayed().send("DBSIZE"));
    }

    @Test
    void withAppendOnlyOffItStillWritesAFreshFile() throws Exception {
        Path other = dir.resolve("fresh.aof");
        keyspace.lock().lock();
        try {
            keyspace.set(new com.prabh.redis.store.Key("k".getBytes()), new com.prabh.redis.store.StringValue("v".getBytes()));
        } finally {
            keyspace.lock().unlock();
        }
        AofRewriter noAof = new AofRewriter(keyspace, null, other);
        noAof.complete(noAof.freeze());
        assertEquals("*3\r\n$3\r\nSET\r\n$1\r\nk\r\n$1\r\nv\r\n", Files.readString(other));
    }

    @Test
    void theCommandRepliesLikeRedis() throws Exception {
        TestClient client = new TestClient(keyspace, new com.prabh.redis.command.server.BgrewriteaofCommand(rewriter));
        assertEquals("+Background append only file rewriting started\r\n", client.send("BGREWRITEAOF"));
        while (rewriter.running()) {
            Thread.sleep(5);
        }
        assertEquals("-ERR wrong number of arguments for 'bgrewriteaof' command\r\n", client.send("BGREWRITEAOF", "x"));
    }
}
