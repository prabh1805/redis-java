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
import static org.junit.jupiter.api.Assertions.assertFalse;

class DelCommandTest {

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
        new DelCommand().execute(command, keyspace, new RespWriter(out));
        return out.toString();
    }

    private void put(String key) {
        keyspace.set(new Key(key.getBytes()), new StringValue("v".getBytes()));
    }

    @Test
    void declaresRedisArity() {
        assertEquals("del", new DelCommand().name());
        assertEquals(-2, new DelCommand().arity());
    }

    @Test
    void countsTheRemovedKeysAndRemovesThem() throws Exception {
        put("a");
        put("b");

        assertEquals(":2\r\n", run("del", "a", "b", "c"));
        assertFalse(keyspace.exists(new Key("a".getBytes())));
        assertFalse(keyspace.exists(new Key("b".getBytes())));
    }

    @Test
    void countsARepeatedKeyOnce() throws Exception {
        put("a");

        assertEquals(":1\r\n", run("del", "a", "a", "a"));
    }

    @Test
    void onAMissingKeyReturnsZero() throws Exception {
        assertEquals(":0\r\n", run("del", "missing"));
    }
}
