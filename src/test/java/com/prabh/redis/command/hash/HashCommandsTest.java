package com.prabh.redis.command.hash;

import com.prabh.redis.command.TestClient;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.store.Key;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;

import static com.prabh.redis.command.TestClient.*;
import static org.junit.jupiter.api.Assertions.*;

// expected replies all checked against real redis
class HashCommandsTest {

    private TestClient client;

    @BeforeEach
    void setUp() {
        client = new TestClient(new HsetCommand(), new HgetCommand(), new HgetallCommand(), new HdelCommand(),
                new SetCommand(), new GetCommand());
    }

    @Test
    void namesAndAritiesMatchRedis() {
        assertEquals("hset", new HsetCommand().name());
        assertEquals(-4, new HsetCommand().arity());
        assertEquals(3, new HgetCommand().arity());
        assertEquals(2, new HgetallCommand().arity());
        assertEquals(-3, new HdelCommand().arity());
    }

    @Test
    void hsetCountsOnlyNewFields() throws Exception {
        assertEquals(integer(2), client.send("HSET", "h", "f1", "v1", "f2", "v2"));
        assertEquals(integer(1), client.send("HSET", "h", "f1", "new", "f3", "v3"));
        assertEquals(integer(0), client.send("HSET", "h", "f3", "v3"));
        assertEquals(bulk("new"), client.send("HGET", "h", "f1"));
    }

    @Test
    void hsetWithTheSameFieldTwiceKeepsTheLastValueAndCountsOnce() throws Exception {
        assertEquals(integer(1), client.send("HSET", "h", "f", "a", "f", "b"));
        assertEquals(bulk("b"), client.send("HGET", "h", "f"));
    }

    @Test
    void hsetWithADanglingFieldIsAnArityErrorAndStoresNothing() throws Exception {
        String err = "-ERR wrong number of arguments for 'hset' command\r\n";
        assertEquals(err, client.send("HSET", "h", "f1"));
        assertEquals(err, client.send("HSET", "h", "f1", "a", "f2"));
        assertFalse(client.keyspace.exists(new Key("h".getBytes())));
    }

    @Test
    void hgetOnAMissingFieldOrKeyIsNil() throws Exception {
        client.send("HSET", "h", "f", "v");
        assertEquals("$-1\r\n", client.send("HGET", "h", "nope"));
        assertEquals("$-1\r\n", client.send("HGET", "missing", "f"));
    }

    @Test
    void hgetallReturnsFieldValuePairsInInsertionOrder() throws Exception {
        client.send("HSET", "h", "f1", "v1", "f2", "v2");
        client.send("HSET", "h", "f1", "new", "f3", "v3");
        assertEquals(array("f1", "new", "f2", "v2", "f3", "v3"), client.send("HGETALL", "h"));
    }

    @Test
    void hgetallOnAMissingKeyIsAnEmptyArray() throws Exception {
        assertEquals("*0\r\n", client.send("HGETALL", "missing"));
    }

    @Test
    void hdelCountsWhatItRemoved() throws Exception {
        client.send("HSET", "h", "f1", "a", "f2", "b", "f3", "c");
        assertEquals(integer(1), client.send("HDEL", "h", "f2", "nope", "f2"));
        assertEquals(integer(0), client.send("HDEL", "h", "nope"));
        assertEquals(integer(0), client.send("HDEL", "missing", "f"));
    }

    @Test
    void removingTheLastFieldDeletesTheKey() throws Exception {
        client.send("HSET", "h", "f1", "a", "f2", "b");
        assertEquals(integer(2), client.send("HDEL", "h", "f1", "f2"));
        assertFalse(client.keyspace.exists(new Key("h".getBytes())));
        assertEquals("*0\r\n", client.send("HGETALL", "h"));
    }

    @Test
    void fieldsAndValuesAreBinarySafe() throws Exception {
        byte[] ffNul = {(byte) 0xFF, 0x00};
        byte[] ff = {(byte) 0xFF};
        assertEquals(":2\r\n", new String(client.sendBytes("HSET".getBytes(), "b".getBytes(), ffNul, new byte[0], new byte[0], ff)));

        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        expected.writeBytes("*4\r\n$2\r\n".getBytes());
        expected.writeBytes(ffNul);
        expected.writeBytes("\r\n$0\r\n\r\n$0\r\n\r\n$1\r\n".getBytes());
        expected.writeBytes(ff);
        expected.writeBytes("\r\n".getBytes());
        assertArrayEquals(expected.toByteArray(), client.sendBytes("HGETALL".getBytes(), "b".getBytes()));
        assertArrayEquals(new byte[]{'$', '1', '\r', '\n', (byte) 0xFF, '\r', '\n'},
                client.sendBytes("HGET".getBytes(), "b".getBytes(), new byte[0]));
    }

    @Test
    void everyHashCommandOnAStringKeyIsWrongType() throws Exception {
        client.send("SET", "s", "x");
        assertEquals(WRONGTYPE, client.send("HSET", "s", "f", "v"));
        assertEquals(WRONGTYPE, client.send("HGET", "s", "f"));
        assertEquals(WRONGTYPE, client.send("HGETALL", "s"));
        assertEquals(WRONGTYPE, client.send("HDEL", "s", "f"));
        assertEquals(bulk("x"), client.send("GET", "s"));
    }

    @Test
    void hsetArityErrorWinsOverWrongType() throws Exception {
        client.send("SET", "s", "x");
        assertEquals("-ERR wrong number of arguments for 'hset' command\r\n", client.send("HSET", "s", "f", "v", "g"));
    }

    @Test
    void getOnAHashIsWrongType() throws Exception {
        client.send("HSET", "h", "f", "v");
        assertEquals(WRONGTYPE, client.send("GET", "h"));
    }
}
