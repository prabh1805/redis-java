package com.prabh.redis.command.set;

import com.prabh.redis.command.TestClient;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.store.Key;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.prabh.redis.command.TestClient.*;
import static org.junit.jupiter.api.Assertions.*;

// expected replies checked against real redis
class SetCommandsTest {

    private TestClient client;

    @BeforeEach
    void setUp() {
        client = new TestClient(new SaddCommand(), new SremCommand(), new SmembersCommand(), new SismemberCommand(),
                new SetCommand(), new GetCommand());
    }

    @Test
    void namesAndAritiesMatchRedis() {
        assertEquals("sadd", new SaddCommand().name());
        assertEquals(-3, new SaddCommand().arity());
        assertEquals(-3, new SremCommand().arity());
        assertEquals(2, new SmembersCommand().arity());
        assertEquals(3, new SismemberCommand().arity());
    }

    @Test
    void saddCountsOnlyNewMembers() throws Exception {
        assertEquals(integer(3), client.send("SADD", "s", "c", "a", "b"));
        assertEquals(integer(0), client.send("SADD", "s", "a", "a"));
        assertEquals(integer(2), client.send("SADD", "s", "d", "d", "e"));
    }

    @Test
    void smembersOrderMatchesRedis() throws Exception {
        client.send("SADD", "s", "c", "a", "b");
        assertEquals(array("c", "a", "b"), client.send("SMEMBERS", "s"));
        client.send("SADD", "n", "30", "10", "20", "-5");
        assertEquals(array("-5", "10", "20", "30"), client.send("SMEMBERS", "n"));
        client.send("SADD", "n", "x");
        assertEquals(array("-5", "10", "20", "30", "x"), client.send("SMEMBERS", "n"));
    }

    @Test
    void sremCountsWhatItRemoved() throws Exception {
        client.send("SADD", "s", "a", "b", "c");
        assertEquals(integer(1), client.send("SREM", "s", "a", "a", "zz"));
        assertEquals(integer(0), client.send("SREM", "missing", "a"));
    }

    @Test
    void removingTheLastMemberDeletesTheKey() throws Exception {
        client.send("SADD", "s", "a", "b");
        assertEquals(integer(2), client.send("SREM", "s", "a", "b"));
        assertFalse(client.keyspace.exists(new Key("s".getBytes())));
        assertEquals("*0\r\n", client.send("SMEMBERS", "s"));
    }

    @Test
    void sismember() throws Exception {
        client.send("SADD", "s", "a");
        assertEquals(integer(1), client.send("SISMEMBER", "s", "a"));
        assertEquals(integer(0), client.send("SISMEMBER", "s", "zz"));
        assertEquals(integer(0), client.send("SISMEMBER", "missing", "a"));
    }

    @Test
    void missingKeyReplies() throws Exception {
        assertEquals("*0\r\n", client.send("SMEMBERS", "missing"));
    }

    @Test
    void arityErrors() throws Exception {
        assertEquals("-ERR wrong number of arguments for 'srem' command\r\n", client.send("SREM", "s"));
        assertEquals("-ERR wrong number of arguments for 'sismember' command\r\n", client.send("SISMEMBER", "s", "a", "b"));
        assertEquals("-ERR wrong number of arguments for 'sadd' command\r\n", client.send("SADD", "s"));
    }

    @Test
    void membersAreBinarySafe() throws Exception {
        byte[] ffNul = {(byte) 0xFF, 0x00};
        client.sendBytes("SADD".getBytes(), "b".getBytes(), ffNul, new byte[0]);
        assertEquals(":1\r\n", new String(client.sendBytes("SISMEMBER".getBytes(), "b".getBytes(), ffNul)));
        assertEquals(":0\r\n", new String(client.sendBytes("SISMEMBER".getBytes(), "b".getBytes(), new byte[]{(byte) 0xFF})));
        assertEquals(":1\r\n", new String(client.sendBytes("SISMEMBER".getBytes(), "b".getBytes(), new byte[0])));
    }

    @Test
    void everySetCommandOnAStringKeyIsWrongType() throws Exception {
        client.send("SET", "str", "x");
        assertEquals(WRONGTYPE, client.send("SADD", "str", "a"));
        assertEquals(WRONGTYPE, client.send("SREM", "str", "a"));
        assertEquals(WRONGTYPE, client.send("SMEMBERS", "str"));
        assertEquals(WRONGTYPE, client.send("SISMEMBER", "str", "a"));
        assertEquals(bulk("x"), client.send("GET", "str"));
    }

    @Test
    void getOnASetIsWrongType() throws Exception {
        client.send("SADD", "s", "a");
        assertEquals(WRONGTYPE, client.send("GET", "s"));
    }
}
