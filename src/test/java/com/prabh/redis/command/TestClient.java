package com.prabh.redis.command;

import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

// runs commands through the real CommandHandler (so arity + WRONGTYPE apply) and hands back the raw reply
public class TestClient {
    public static final String WRONGTYPE = "-WRONGTYPE Operation against a key holding the wrong kind of value\r\n";

    public final Keyspace keyspace;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final CommandHandler handler;

    public TestClient(Command... commands) {
        this(new Keyspace(), commands);
    }

    public TestClient(Keyspace keyspace, Command... commands) {
        this.keyspace = keyspace;
        this.handler = new CommandHandler(new RespWriter(out), keyspace, new CommandRegistry(List.of(commands)));
    }

    public byte[] sendBytes(byte[]... args) throws Exception {
        out.reset();
        handler.handle(new ArrayList<>(List.of(args)));
        return out.toByteArray();
    }

    // ISO-8859-1 so every byte maps to exactly one char and nothing gets mangled
    public String send(String... args) throws Exception {
        byte[][] bytes = new byte[args.length][];
        for (int i = 0; i < args.length; i++) {
            bytes[i] = args[i].getBytes(StandardCharsets.ISO_8859_1);
        }
        return new String(sendBytes(bytes), StandardCharsets.ISO_8859_1);
    }

    public static String array(String... items) {
        StringBuilder sb = new StringBuilder("*" + items.length + "\r\n");
        for (String item : items) {
            sb.append('$').append(item.length()).append("\r\n").append(item).append("\r\n");
        }
        return sb.toString();
    }

    public static String bulk(String s) {
        return "$" + s.length() + "\r\n" + s + "\r\n";
    }

    public static String integer(long n) {
        return ":" + n + "\r\n";
    }
}
