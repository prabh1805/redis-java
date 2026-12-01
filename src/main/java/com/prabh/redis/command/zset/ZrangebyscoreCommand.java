package com.prabh.redis.command.zset;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.Type;
import com.prabh.redis.store.ZSetValue;
import com.prabh.redis.util.Numbers;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

public class ZrangebyscoreCommand implements Command {

    private static final String NOT_A_FLOAT = "ERR min or max is not a float";

    @Override
    public String name() {
        return "zrangebyscore";
    }

    @Override
    public int arity() {
        return -4;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        // redis reads the options before min/max, so their errors come first
        boolean withScores = false;
        long offset = 0;
        long count = -1;
        int i = 4;
        while (i < args.size()) {
            int remaining = args.size() - i;
            if (remaining >= 3 && ZsetReplies.is(args.get(i), "limit")) {
                Long o = Numbers.parseLong(args.get(i + 1));
                Long c = o == null ? null : Numbers.parseLong(args.get(i + 2));
                if (c == null) {
                    writer.writeError(Numbers.NOT_AN_INTEGER);
                    return;
                }
                offset = o;
                count = c;
                i += 3;
                continue;
            }
            if (ZsetReplies.is(args.get(i), "withscores")) {
                withScores = true;
                i++;
                continue;
            }
            writer.writeError("ERR syntax error");
            return;
        }

        byte[] min = args.get(2);
        byte[] max = args.get(3);
        boolean minExclusive = min.length > 0 && min[0] == '(';
        boolean maxExclusive = max.length > 0 && max[0] == '(';
        Double minScore = Numbers.parseRangeBound(minExclusive ? tail(min) : min);
        Double maxScore = Numbers.parseRangeBound(maxExclusive ? tail(max) : max);
        if (minScore == null || maxScore == null) {
            writer.writeError(NOT_A_FLOAT);
            return;
        }

        if (!(keyspace.get(new Key(args.get(1)), Type.ZSET) instanceof ZSetValue zset)) {
            writer.writeArray(List.of());
            return;
        }
        ZsetReplies.writeRange(writer,
                zset.rangeByScore(minScore, minExclusive, maxScore, maxExclusive, offset, count), withScores);
    }

    private static byte[] tail(byte[] bytes) {
        return Arrays.copyOfRange(bytes, 1, bytes.length);
    }
}
