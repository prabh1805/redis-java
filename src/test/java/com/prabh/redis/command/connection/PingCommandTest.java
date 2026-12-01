package com.prabh.redis.command.connection;

import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PingCommandTest {

    private String run(String... args) throws Exception {
        List<byte[]> command = new ArrayList<>();
        for (String arg : args) {
            command.add(arg.getBytes());
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PingCommand().execute(command, new Keyspace(), new RespWriter(out));
        return out.toString();
    }

    @Test
    void declaresRedisArity() {
        assertEquals("ping", new PingCommand().name());
        assertEquals(-1, new PingCommand().arity());
    }

    @Test
    void withNoArgumentRepliesPong() throws Exception {
        assertEquals("+PONG\r\n", run("ping"));
    }

    @Test
    void withAnArgumentRepliesWithThatArgumentAsBulkString() throws Exception {
        assertEquals("$5\r\nhello\r\n", run("ping", "hello"));
    }

    @Test
    void withMoreThanOneArgumentIsAnArityError() throws Exception {
        assertEquals("-ERR wrong number of arguments for 'ping' command\r\n", run("ping", "a", "b"));
    }
}
