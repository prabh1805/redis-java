package com.prabh.redis.command.string;

import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.ListValue;
import com.prabh.redis.store.StringValue;
import com.prabh.redis.store.WrongTypeException;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GetCommandTest {

    private final Keyspace keyspace = new Keyspace();
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    private void get(String key) throws Exception {
        new GetCommand().execute(List.of("get".getBytes(), key.getBytes()), keyspace, new RespWriter(out));
    }

    @Test
    void declaresRedisArity() {
        assertEquals("get", new GetCommand().name());
        assertEquals(2, new GetCommand().arity());
    }

    @Test
    void returnsTheStoredBytes() throws Exception {
        keyspace.set(new Key("k".getBytes()), new StringValue("v".getBytes()));
        get("k");
        assertEquals("$1\r\nv\r\n", out.toString());
    }

    @Test
    void missingKeyIsNil() throws Exception {
        get("k");
        assertEquals("$-1\r\n", out.toString());
    }

    @Test
    void keyOfAnotherTypeIsWrongTypeAndWritesNothing() {
        keyspace.set(new Key("k".getBytes()), new ListValue());

        assertThrows(WrongTypeException.class, () -> get("k"));
        assertEquals(0, out.size());
    }
}
