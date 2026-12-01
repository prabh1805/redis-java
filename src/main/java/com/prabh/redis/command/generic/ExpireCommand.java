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

public class ExpireCommand implements Command {

    // real redis options we haven't built - a syntax error, never ignored
    private static final List<String> UNSUPPORTED_OPTIONS = List.of("nx", "xx", "gt", "lt");

    @Override
    public String name() {
        return "expire";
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
        // options come first in redis, even before the seconds are read
        boolean sawOption = false;
        for (int i = 3; i < args.size(); i++) {
            String option = new String(args.get(i), StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
            if (!UNSUPPORTED_OPTIONS.contains(option)) {
                writer.writeError(unsupportedOption(args.get(i)));
                return;
            }
            sawOption = true;
        }
        if (sawOption) {
            writer.writeError("ERR syntax error");
            return;
        }

        Long seconds = Numbers.parseLong(args.get(2));
        if (seconds == null) {
            writer.writeError(Numbers.NOT_AN_INTEGER);
            return;
        }
        long now = keyspace.now();
        // same overflow checks as redis: seconds -> ms, then ms + now
        if (seconds > Long.MAX_VALUE / 1000 || seconds < Long.MIN_VALUE / 1000
                || seconds * 1000 > Long.MAX_VALUE - now) {
            writer.writeError("ERR invalid expire time in 'expire' command");
            return;
        }

        Key key = new Key(args.get(1));
        if (!keyspace.exists(key)) {
            writer.writeInteger(0);
            return;
        }
        long deadline = now + seconds * 1000;
        // zero or negative: already expired, so it just goes
        if (deadline <= now) {
            keyspace.delete(key);
            writer.writeInteger(1);
            return;
        }
        keyspace.setExpiry(key, deadline);
        writer.writeInteger(1);
    }

    // logged as PEXPIREAT with the deadline it really set, or DEL if it removed the key
    @Override
    public List<List<byte[]>> toLog(List<byte[]> args, Keyspace keyspace) {
        return PexpireatCommand.logExpiry(args.get(1), keyspace);
    }

    private static byte[] unsupportedOption(byte[] option) {
        ByteArrayOutputStream msg = new ByteArrayOutputStream();
        msg.writeBytes("ERR Unsupported option ".getBytes(StandardCharsets.US_ASCII));
        ErrorText.appendClientBytes(msg, option, Integer.MAX_VALUE);
        return msg.toByteArray();
    }
}
