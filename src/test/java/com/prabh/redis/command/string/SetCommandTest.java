package com.prabh.redis.command.string;

import com.prabh.redis.command.TestClient;
import com.prabh.redis.command.generic.TypeCommand;
import com.prabh.redis.command.list.LpushCommand;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SetCommandTest {

    private final TestClient client = new TestClient(new SetCommand(), new GetCommand(), new LpushCommand(), new TypeCommand());

    @Test
    void declaresRedisArity() {
        assertEquals("set", new SetCommand().name());
        assertEquals(-3, new SetCommand().arity());
    }

    @Test
    void storesAndOverwrites() throws Exception {
        assertEquals("+OK\r\n", client.send("SET", "k", "a"));
        assertEquals("+OK\r\n", client.send("SET", "k", "b"));
        assertEquals("$1\r\nb\r\n", client.send("GET", "k"));
    }

    // SET doesn't care what was there before - it replaces any type, like redis
    @Test
    void replacesAKeyOfAnotherType() throws Exception {
        client.send("LPUSH", "k", "a");
        assertEquals("+OK\r\n", client.send("SET", "k", "v"));
        assertEquals("+string\r\n", client.send("TYPE", "k"));
    }

    // NX / EX / GET etc aren't supported yet, so they're an error, never silently ignored
    @Test
    void optionsWeDontSupportAreASyntaxErrorAndStoreNothing() throws Exception {
        assertEquals("-ERR syntax error\r\n", client.send("SET", "k", "v", "NX"));
        assertEquals("-ERR syntax error\r\n", client.send("SET", "k", "v", "EX", "10"));
        assertEquals("$-1\r\n", client.send("GET", "k"));
    }

    @Test
    void valuesAreBinarySafe() throws Exception {
        byte[] value = {(byte) 0xFF, 0x00, '\r', '\n'};
        client.sendBytes("SET".getBytes(), "k".getBytes(), value);
        assertArrayEquals(new byte[]{'$', '4', '\r', '\n', (byte) 0xFF, 0x00, '\r', '\n', '\r', '\n'},
                client.sendBytes("GET".getBytes(), "k".getBytes()));
    }
}
