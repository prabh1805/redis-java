package com.prabh.redis.command.generic;

import com.prabh.redis.command.TestClient;
import com.prabh.redis.command.hash.HsetCommand;
import com.prabh.redis.command.list.LpushCommand;
import com.prabh.redis.command.set.SaddCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.command.zset.ZaddCommand;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TypeCommandTest {

    private final TestClient client = new TestClient(new TypeCommand(), new SetCommand(), new LpushCommand(),
            new HsetCommand(), new SaddCommand(), new ZaddCommand(), new DelCommand());

    @Test
    void declaresRedisArity() {
        assertEquals("type", new TypeCommand().name());
        assertEquals(2, new TypeCommand().arity());
    }

    @Test
    void namesEveryTypeAsASimpleString() throws Exception {
        client.send("SET", "s", "x");
        client.send("LPUSH", "l", "a");
        client.send("HSET", "h", "f", "v");
        client.send("SADD", "st", "a");
        client.send("ZADD", "z", "1", "a");

        assertEquals("+string\r\n", client.send("TYPE", "s"));
        assertEquals("+list\r\n", client.send("TYPE", "l"));
        assertEquals("+hash\r\n", client.send("TYPE", "h"));
        assertEquals("+set\r\n", client.send("TYPE", "st"));
        assertEquals("+zset\r\n", client.send("TYPE", "z"));
    }

    @Test
    void missingKeyIsNone() throws Exception {
        assertEquals("+none\r\n", client.send("TYPE", "missing"));
    }

    @Test
    void followsTheKeyWhenItIsReplacedOrDeleted() throws Exception {
        client.send("LPUSH", "k", "a");
        client.send("SET", "k", "x");
        assertEquals("+string\r\n", client.send("TYPE", "k"));
        client.send("DEL", "k");
        assertEquals("+none\r\n", client.send("TYPE", "k"));
    }

    @Test
    void arityErrors() throws Exception {
        assertEquals("-ERR wrong number of arguments for 'type' command\r\n", client.send("TYPE"));
        assertEquals("-ERR wrong number of arguments for 'type' command\r\n", client.send("TYPE", "a", "b"));
    }
}
