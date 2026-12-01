package com.prabh.redis.command.generic;

import com.prabh.redis.command.TestClient;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.command.string.SetexCommand;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DbsizeCommandTest {

    private long now = 1_764_000_000_000L;
    private final TestClient client = new TestClient(new Keyspace(() -> now), new DbsizeCommand(), new SetCommand(),
            new SetexCommand(), new ExistsCommand(), new DelCommand());

    @Test
    void declaresRedisArity() {
        assertEquals("dbsize", new DbsizeCommand().name());
        assertEquals(1, new DbsizeCommand().arity());
    }

    @Test
    void countsKeys() throws Exception {
        assertEquals(":0\r\n", client.send("DBSIZE"));
        client.send("SET", "a", "1");
        client.send("SET", "b", "2");
        assertEquals(":2\r\n", client.send("DBSIZE"));
        client.send("DEL", "a");
        assertEquals(":1\r\n", client.send("DBSIZE"));
    }

    // real redis does this too: an expired key still counts until something removes it
    @Test
    void countsExpiredKeysUntilSomethingTouchesThem() throws Exception {
        client.send("SET", "a", "1");
        client.send("SETEX", "b", "1", "v");
        now += 1001;
        assertEquals(":2\r\n", client.send("DBSIZE"));
        assertEquals(":0\r\n", client.send("EXISTS", "b"));
        assertEquals(":1\r\n", client.send("DBSIZE"));
    }

    @Test
    void arityError() throws Exception {
        assertEquals("-ERR wrong number of arguments for 'dbsize' command\r\n", client.send("DBSIZE", "x"));
    }
}
