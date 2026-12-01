package com.prabh.redis.command.generic;

import com.prabh.redis.command.TestClient;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// replies checked against real redis
class PexpireatCommandTest {

    private final long now = 1_764_000_000_000L;
    private final TestClient client = new TestClient(new Keyspace(() -> now), new PexpireatCommand(), new SetCommand(),
            new TtlCommand(), new ExistsCommand());

    @Test
    void setsAnAbsoluteDeadline() throws Exception {
        assertEquals(-3, new PexpireatCommand().arity());
        assertTrue(new PexpireatCommand().isWrite());
        client.send("SET", "k", "v");
        assertEquals(":1\r\n", client.send("PEXPIREAT", "k", Long.toString(now + 100_000)));
        assertEquals(":100\r\n", client.send("TTL", "k"));
        assertEquals(":1\r\n", client.send("PEXPIREAT", "k", "9223372036854775807"));
    }

    @Test
    void aPastTimeDeletesAndAMissingKeyIsZero() throws Exception {
        assertEquals(":0\r\n", client.send("PEXPIREAT", "missing", "1"));
        client.send("SET", "k", "v");
        assertEquals(":1\r\n", client.send("PEXPIREAT", "k", "-9223372036854775808"));
        assertEquals(":0\r\n", client.send("EXISTS", "k"));
    }

    @Test
    void errors() throws Exception {
        client.send("SET", "k", "v");
        assertEquals("-ERR value is not an integer or out of range\r\n", client.send("PEXPIREAT", "k", "x"));
        assertEquals("-ERR Unsupported option BOGUS\r\n", client.send("PEXPIREAT", "k", "1", "BOGUS"));
        assertEquals("-ERR wrong number of arguments for 'pexpireat' command\r\n", client.send("PEXPIREAT", "k"));
    }
}
