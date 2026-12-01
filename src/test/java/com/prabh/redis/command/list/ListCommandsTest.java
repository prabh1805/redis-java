package com.prabh.redis.command.list;

import com.prabh.redis.command.TestClient;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.store.Key;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;

import static com.prabh.redis.command.TestClient.*;
import static org.junit.jupiter.api.Assertions.*;

// all six list commands together - they only make sense as a group.
// every expected reply here was checked against real redis
class ListCommandsTest {

    private TestClient client;

    @BeforeEach
    void setUp() {
        client = new TestClient(new LpushCommand(), new RpushCommand(), new LpopCommand(), new RpopCommand(),
                new LrangeCommand(), new LlenCommand(), new SetCommand(), new GetCommand());
    }

    private boolean exists(String key) {
        return client.keyspace.exists(new Key(key.getBytes()));
    }

    @Test
    void namesAndAritiesMatchRedis() {
        assertEquals(-3, new LpushCommand().arity());
        assertEquals(-3, new RpushCommand().arity());
        assertEquals(-2, new LpopCommand().arity());
        assertEquals(-2, new RpopCommand().arity());
        assertEquals(4, new LrangeCommand().arity());
        assertEquals(2, new LlenCommand().arity());
        assertEquals("lpush", new LpushCommand().name());
        assertEquals("rpop", new RpopCommand().name());
    }

    // ---- push ----

    @Test
    void pushesReturnTheNewLength() throws Exception {
        assertEquals(integer(5), client.send("RPUSH", "l", "a", "b", "c", "d", "e"));
        assertEquals(integer(7), client.send("LPUSH", "l", "z", "y"));
        assertEquals(array("y", "z", "a", "b", "c", "d", "e"), client.send("LRANGE", "l", "0", "-1"));
    }

    @Test
    void lpushWithManyValuesPutsTheLastOneFirst() throws Exception {
        client.send("LPUSH", "m", "a", "b", "c");
        assertEquals(array("c", "b", "a"), client.send("LRANGE", "m", "0", "-1"));
    }

    @Test
    void pushWithNoValueIsAnArityError() throws Exception {
        assertEquals("-ERR wrong number of arguments for 'lpush' command\r\n", client.send("LPUSH", "l"));
        assertFalse(exists("l"));
    }

    // ---- pop ----

    @Test
    void popWithoutCountReturnsOneElement() throws Exception {
        client.send("RPUSH", "l", "a", "b", "c");
        assertEquals(bulk("a"), client.send("LPOP", "l"));
        assertEquals(bulk("c"), client.send("RPOP", "l"));
    }

    @Test
    void popWithCountReturnsAnArray() throws Exception {
        client.send("RPUSH", "l", "a", "b", "c", "d");
        assertEquals(array("a", "b"), client.send("LPOP", "l", "2"));
        assertEquals(array("d"), client.send("RPOP", "l", "1"));
    }

    @Test
    void popCountLargerThanTheListTakesWhatIsThere() throws Exception {
        client.send("RPUSH", "l", "a", "b");
        assertEquals(array("a", "b"), client.send("LPOP", "l", "9223372036854775807"));
    }

    @Test
    void popCountZeroOnAnExistingListIsAnEmptyArrayAndRemovesNothing() throws Exception {
        client.send("RPUSH", "l", "a");
        assertEquals("*0\r\n", client.send("RPOP", "l", "0"));
        assertEquals(integer(1), client.send("LLEN", "l"));
    }

    @Test
    void popOnAMissingKeyIsNilOrNullArrayDependingOnCount() throws Exception {
        assertEquals("$-1\r\n", client.send("LPOP", "missing"));
        assertEquals("*-1\r\n", client.send("LPOP", "missing", "2"));
        assertEquals("*-1\r\n", client.send("RPOP", "missing", "0"));
    }

    @Test
    void popWithABadCountSaysOutOfRange() throws Exception {
        String err = "-ERR value is out of range, must be positive\r\n";
        assertEquals(err, client.send("LPOP", "l", "-1"));
        assertEquals(err, client.send("LPOP", "l", "x"));
        assertEquals(err, client.send("LPOP", "l", "9223372036854775808"));
    }

    @Test
    void popWithTwoCountsIsAnArityError() throws Exception {
        assertEquals("-ERR wrong number of arguments for 'lpop' command\r\n", client.send("LPOP", "l", "1", "2"));
        assertEquals("-ERR wrong number of arguments for 'rpop' command\r\n", client.send("RPOP", "l", "1", "2"));
    }

    // ---- empty list deletes the key ----

    @Test
    void poppingTheLastElementDeletesTheKey() throws Exception {
        client.send("RPUSH", "l", "a");
        client.send("LPOP", "l");
        assertFalse(exists("l"));
        assertEquals("$-1\r\n", client.send("LPOP", "l"));
    }

    @Test
    void poppingEverythingWithACountDeletesTheKey() throws Exception {
        client.send("RPUSH", "l", "a", "b");
        client.send("RPOP", "l", "100");
        assertFalse(exists("l"));
    }

    // ---- lrange / llen ----

    @Test
    void lrangeOnAMissingKeyIsAnEmptyArray() throws Exception {
        assertEquals("*0\r\n", client.send("LRANGE", "missing", "0", "-1"));
    }

    @Test
    void lrangeRejectsNonIntegers() throws Exception {
        client.send("RPUSH", "l", "a");
        String err = "-ERR value is not an integer or out of range\r\n";
        assertEquals(err, client.send("LRANGE", "l", "x", "1"));
        assertEquals(err, client.send("LRANGE", "l", "01", "+2"));
        assertEquals(err, client.send("LRANGE", "l", "0", "99999999999999999999"));
    }

    @Test
    void llenCountsAndIsZeroForAMissingKey() throws Exception {
        client.send("RPUSH", "l", "a", "b");
        assertEquals(integer(2), client.send("LLEN", "l"));
        assertEquals(integer(0), client.send("LLEN", "missing"));
    }

    @Test
    void elementsAreBinarySafe() throws Exception {
        byte[] binary = {(byte) 0xFF, 0x00};
        client.sendBytes("RPUSH".getBytes(), "l".getBytes(), binary, new byte[0]);

        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        expected.writeBytes("*2\r\n$2\r\n".getBytes());
        expected.writeBytes(binary);
        expected.writeBytes("\r\n$0\r\n\r\n".getBytes());
        assertArrayEquals(expected.toByteArray(), client.sendBytes("LRANGE".getBytes(), "l".getBytes(), "0".getBytes(), "-1".getBytes()));
    }

    // ---- wrong type ----

    @Test
    void everyListCommandOnAStringKeyIsWrongTypeAndLeavesItAlone() throws Exception {
        client.send("SET", "s", "x");
        assertEquals(WRONGTYPE, client.send("LPUSH", "s", "a"));
        assertEquals(WRONGTYPE, client.send("RPUSH", "s", "a"));
        assertEquals(WRONGTYPE, client.send("LPOP", "s"));
        assertEquals(WRONGTYPE, client.send("RPOP", "s", "1"));
        assertEquals(WRONGTYPE, client.send("LPOP", "s", "0"));
        assertEquals(WRONGTYPE, client.send("LRANGE", "s", "0", "1"));
        assertEquals(WRONGTYPE, client.send("LLEN", "s"));
        assertEquals(bulk("x"), client.send("GET", "s"));
    }

    @Test
    void argumentErrorsWinOverWrongType() throws Exception {
        client.send("SET", "s", "x");
        assertEquals("-ERR value is not an integer or out of range\r\n", client.send("LRANGE", "s", "a", "b"));
        assertEquals("-ERR value is out of range, must be positive\r\n", client.send("LPOP", "s", "x"));
    }

    @Test
    void getOnAListIsWrongType() throws Exception {
        client.send("LPUSH", "l", "a");
        assertEquals(WRONGTYPE, client.send("GET", "l"));
    }
}
