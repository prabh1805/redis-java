package com.prabh.redis.command.connection;

import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EchoCommandTest {

    @Test
    void declaresRedisArity() {
        assertEquals("echo", new EchoCommand().name());
        assertEquals(2, new EchoCommand().arity());
    }

    @Test
    void repliesWithItsArgumentBinarySafe() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] payload = {(byte) 0xFF, 0x00, 'a'};
        new EchoCommand().execute(List.of("echo".getBytes(), payload), new Keyspace(), new RespWriter(out));

        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        expected.write("$3\r\n".getBytes());
        expected.write(payload);
        expected.write("\r\n".getBytes());
        assertEquals(new String(expected.toByteArray(), java.nio.charset.StandardCharsets.ISO_8859_1),
                new String(out.toByteArray(), java.nio.charset.StandardCharsets.ISO_8859_1));
    }
}
