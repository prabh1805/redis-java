package com.prabh.redis.command.generic;

import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.StringValue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ExistsCommandTest {

    private Keyspace keyspace;

    @BeforeEach
    void setUp() {
        keyspace = new Keyspace();
    }

    private String run(String... args) throws Exception {
        List<byte[]> command = new ArrayList<>();
        for (String arg : args) {
            command.add(arg.getBytes());
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new ExistsCommand().execute(command, keyspace, new RespWriter(out));
        return out.toString();
    }

    private void put(String key) {
        keyspace.set(new Key(key.getBytes()), new StringValue("v".getBytes()));
    }

    @Test
    void declaresRedisArity() {
        assertEquals("exists", new ExistsCommand().name());
        assertEquals(-2, new ExistsCommand().arity());
    }

    @Test
    void countsThePresentKeys() throws Exception {
        put("a");
        put("b");

        assertEquals(":2\r\n", run("exists", "a", "b", "c"));
    }

    @Test
    void countsARepeatedKeyEachTime() throws Exception {
        put("a");

        assertEquals(":3\r\n", run("exists", "a", "a", "a"));
    }

    @Test
    void onAMissingKeyReturnsZero() throws Exception {
        assertEquals(":0\r\n", run("exists", "missing"));
    }
}
