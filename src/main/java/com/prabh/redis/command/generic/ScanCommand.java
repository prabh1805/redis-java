package com.prabh.redis.command.generic;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.util.Glob;
import com.prabh.redis.util.Numbers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// SCAN cursor [MATCH pattern] [COUNT n] [TYPE t]. a cursor walk in small steps, so it never holds
// the lock for long - the reason redis has it at all, instead of only KEYS
public class ScanCommand implements Command {

    @Override
    public String name() {
        return "scan";
    }

    @Override
    public int arity() {
        return -2;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        Long cursor = parseCursor(args.get(1));
        if (cursor == null) {
            writer.writeError("ERR invalid cursor");
            return;
        }
        byte[] pattern = null;
        long count = 10;
        String type = null;
        for (int i = 2; i < args.size(); i++) {
            String option = new String(args.get(i), StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
            boolean hasValue = i + 1 < args.size();
            if (option.equals("count") && hasValue) {
                Long n = Numbers.parseLong(args.get(++i));
                if (n == null) {
                    writer.writeError(Numbers.NOT_AN_INTEGER);
                    return;
                }
                if (n < 1) {
                    writer.writeError("ERR syntax error");
                    return;
                }
                count = n;
            } else if (option.equals("match") && hasValue) {
                pattern = args.get(++i);
            } else if (option.equals("type") && hasValue) {
                type = new String(args.get(++i), StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
            } else if (option.equals("novalues")) {
                writer.writeError("ERR NOVALUES option can only be used in HSCAN");
                return;
            } else {
                writer.writeError("ERR syntax error");
                return;
            }
        }

        List<byte[]> found = new ArrayList<>();
        byte[] matchPattern = pattern;
        String matchType = type;
        long next = keyspace.scan(cursor, (int) Math.min(count, Integer.MAX_VALUE), (key, value) -> {
            if ((matchPattern == null || Glob.matchesAll(matchPattern) || Glob.matches(matchPattern, key.bytes()))
                    && (matchType == null || value.type().name().toLowerCase(Locale.ROOT).equals(matchType))) {
                found.add(key.bytes());
            }
        });
        writer.writeArrayHeader(2);
        writer.writeBulkString(Long.toUnsignedString(next).getBytes(StandardCharsets.US_ASCII));
        writer.writeArray(found);
    }

    // redis takes any unsigned 64-bit number as a cursor. ours are slot positions, so anything past
    // the end just means "start from the top", same as a stale cursor after the keyspace shrank
    private static Long parseCursor(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > 20) {
            return null;
        }
        for (byte b : bytes) {
            if (b < '0' || b > '9') {
                return null;
            }
        }
        try {
            long value = Long.parseUnsignedLong(new String(bytes, StandardCharsets.US_ASCII));
            return value < 0 ? Long.MAX_VALUE : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
