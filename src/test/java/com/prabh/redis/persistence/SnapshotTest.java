package com.prabh.redis.persistence;

import com.prabh.redis.command.Command;
import com.prabh.redis.command.TestClient;
import com.prabh.redis.command.generic.DbsizeCommand;
import com.prabh.redis.command.generic.ExpireCommand;
import com.prabh.redis.command.generic.TtlCommand;
import com.prabh.redis.command.hash.HgetallCommand;
import com.prabh.redis.command.hash.HsetCommand;
import com.prabh.redis.command.list.LrangeCommand;
import com.prabh.redis.command.list.RpushCommand;
import com.prabh.redis.command.server.BgsaveCommand;
import com.prabh.redis.command.server.SaveCommand;
import com.prabh.redis.command.set.SaddCommand;
import com.prabh.redis.command.set.SmembersCommand;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.command.zset.ZaddCommand;
import com.prabh.redis.command.zset.ZrangeCommand;
import com.prabh.redis.command.zset.ZscoreCommand;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class SnapshotTest {

    @TempDir
    Path dir;

    private long now = 1_764_000_000_000L;
    private Path file;
    private Keyspace keyspace;
    private SnapshotSaver saver;
    private TestClient client;

    private Command[] commands() {
        return new Command[]{new SetCommand(), new GetCommand(), new ExpireCommand(), new TtlCommand(), new RpushCommand(),
                new LrangeCommand(), new HsetCommand(), new HgetallCommand(), new SaddCommand(), new SmembersCommand(),
                new ZaddCommand(), new ZrangeCommand(), new ZscoreCommand(), new DbsizeCommand(),
                new SaveCommand(saver), new BgsaveCommand(saver)};
    }

    @BeforeEach
    void setUp() {
        file = dir.resolve("dump.rjdb");
        keyspace = new Keyspace(() -> now);
        saver = new SnapshotSaver(keyspace, file);
        client = new TestClient(keyspace, commands());
    }

    private TestClient loaded() throws IOException {
        Keyspace fresh = new Keyspace(() -> now);
        fresh.lock().lock();
        try {
            Snapshot.load(file, fresh);
        } finally {
            fresh.lock().unlock();
        }
        return new TestClient(fresh, commands());
    }

    @Test
    void everyTypeComesBackExactly() throws Exception {
        client.send("SET", "s", "v");
        client.sendBytes("SET".getBytes(), new byte[]{(byte) 0xFF, 0}, new byte[]{0, '\r', '\n', (byte) 0xFE});
        client.send("RPUSH", "l", "a", "b", "c");
        client.send("HSET", "h", "z", "1", "a", "2");
        client.send("SADD", "ints", "30", "10", "20");
        client.send("SADD", "mixed", "b", "a", "3");
        client.send("ZADD", "zs", "0.1", "tenth", "-inf", "low", "5e-324", "tiny", "1", "b", "1", "a");
        client.send("EXPIRE", "s", "100");
        assertEquals("+OK\r\n", client.send("SAVE"));

        TestClient back = loaded();
        assertEquals("$1\r\nv\r\n", back.send("GET", "s"));
        assertEquals(":100\r\n", back.send("TTL", "s"));
        assertArrayEquals(new byte[]{'$', '4', '\r', '\n', 0, '\r', '\n', (byte) 0xFE, '\r', '\n'},
                back.sendBytes("GET".getBytes(), new byte[]{(byte) 0xFF, 0}));
        assertEquals(TestClient.array("a", "b", "c"), back.send("LRANGE", "l", "0", "-1"));
        assertEquals(TestClient.array("z", "1", "a", "2"), back.send("HGETALL", "h"));
        assertEquals(TestClient.array("10", "20", "30"), back.send("SMEMBERS", "ints"));
        assertEquals(TestClient.array("b", "a", "3"), back.send("SMEMBERS", "mixed"));
        assertEquals(client.send("ZRANGE", "zs", "0", "-1", "WITHSCORES"), back.send("ZRANGE", "zs", "0", "-1", "WITHSCORES"));
        assertEquals("$3\r\n0.1\r\n", back.send("ZSCORE", "zs", "tenth"));
        assertEquals(":7\r\n", back.send("DBSIZE"));
    }

    @Test
    void keysThatExpiredWhileOnDiskAreSkipped() throws Exception {
        client.send("SET", "k", "v");
        client.send("EXPIRE", "k", "10");
        client.send("SET", "stays", "v");
        client.send("SAVE");
        now += 20_000;
        assertEquals(":1\r\n", loaded().send("DBSIZE"));
    }

    @Test
    void aDamagedFileIsRefused() throws Exception {
        client.send("SET", "k", "value");
        client.send("SAVE");
        byte[] bytes = Files.readAllBytes(file);
        bytes[10] ^= 1;
        Files.write(file, bytes);
        IOException e = assertThrows(IOException.class, this::loaded);
        assertTrue(e.getMessage().contains("checksum"), e.getMessage());
    }

    @Test
    void aTruncatedFileIsRefused() throws Exception {
        client.send("SET", "k", "value");
        client.send("SAVE");
        byte[] bytes = Files.readAllBytes(file);
        Files.write(file, java.util.Arrays.copyOf(bytes, bytes.length - 3));
        assertThrows(IOException.class, this::loaded);
    }

    @Test
    void somethingElseEntirelyIsRefused() throws Exception {
        Files.writeString(file, "this is not a snapshot at all");
        assertThrows(IOException.class, this::loaded);
    }

    @Test
    void theFileLayoutIsTheDocumentedOne() throws Exception {
        client.send("SET", "k", "v");
        client.send("SAVE");
        byte[] b = Files.readAllBytes(file);
        // "RJDB" 1 | type 1 | len 1 "k" | deadline -1 | len 1 "v" | 0xFF | crc
        byte[] start = {'R', 'J', 'D', 'B', 1, 1, 0, 0, 0, 1, 'k', -1, -1, -1, -1, -1, -1, -1, -1, 0, 0, 0, 1, 'v', (byte) 0xFF};
        assertArrayEquals(start, java.util.Arrays.copyOf(b, start.length));
        assertEquals(start.length + 8, b.length);
    }

    @Test
    void bgsaveWritesInTheBackgroundAndSaysSo() throws Exception {
        client.send("SET", "k", "v");
        assertEquals("+Background saving started\r\n", client.send("BGSAVE"));
        while (saver.running()) {
            Thread.sleep(5);
        }
        assertEquals("$1\r\nv\r\n", loaded().send("GET", "k"));
        assertEquals("+Background saving started\r\n", client.send("BGSAVE", "SCHEDULE"));
        while (saver.running()) {
            Thread.sleep(5);
        }
        assertEquals("-ERR syntax error\r\n", client.send("BGSAVE", "x"));
        assertEquals("-ERR wrong number of arguments for 'save' command\r\n", client.send("SAVE", "x"));
        assertFalse(Files.exists(dir.resolve("dump.rjdb.tmp")));
    }
}
