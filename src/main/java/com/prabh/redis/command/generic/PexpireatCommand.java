package com.prabh.redis.command.generic;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.util.ErrorText;
import com.prabh.redis.util.Numbers;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

// PEXPIREAT key unix-ms. what EXPIRE and SETEX turn into in the AOF, so a replay lands on the
// same moment instead of starting the TTL over. no overflow error here, any 64-bit time is fine
public class PexpireatCommand implements Command {

    private static final List<String> UNSUPPORTED_OPTIONS = List.of("nx", "xx", "gt", "lt");

    @Override
    public String name() {
        return "pexpireat";
    }

    @Override
    public int arity() {
        return -3;
    }

    @Override
    public boolean isWrite() {
        return true;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        boolean sawOption = false;
        for (int i = 3; i < args.size(); i++) {
            String option = new String(args.get(i), StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
            if (!UNSUPPORTED_OPTIONS.contains(option)) {
                ByteArrayOutputStream msg = new ByteArrayOutputStream();
                msg.writeBytes("ERR Unsupported option ".getBytes(StandardCharsets.US_ASCII));
                ErrorText.appendClientBytes(msg, args.get(i), Integer.MAX_VALUE);
                writer.writeError(msg.toByteArray());
                return;
            }
            sawOption = true;
        }
        if (sawOption) {
            writer.writeError("ERR syntax error");
            return;
        }
        Long when = Numbers.parseLong(args.get(2));
        if (when == null) {
            writer.writeError(Numbers.NOT_AN_INTEGER);
            return;
        }
        Key key = new Key(args.get(1));
        if (!keyspace.exists(key)) {
            writer.writeInteger(0);
            return;
        }
        if (when <= keyspace.now()) {
            keyspace.delete(key);
            writer.writeInteger(1);
            return;
        }
        keyspace.setExpiry(key, when);
        writer.writeInteger(1);
    }

    @Override
    public List<List<byte[]>> toLog(List<byte[]> args, Keyspace keyspace) {
        return logExpiry(args.get(1), keyspace);
    }

    // the log line for "key now has whatever TTL it has": PEXPIREAT with the deadline, DEL if the
    // key went away, nothing if it has no TTL
    public static List<List<byte[]>> logExpiry(byte[] keyBytes, Keyspace keyspace) {
        Key key = new Key(keyBytes);
        if (!keyspace.exists(key)) {
            return List.of(List.of("DEL".getBytes(), keyBytes));
        }
        Long deadline = keyspace.expiry(key);
        if (deadline == null) {
            return List.of();
        }
        return List.of(List.of("PEXPIREAT".getBytes(), keyBytes, Long.toString(deadline).getBytes()));
    }
}
