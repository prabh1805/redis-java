package com.prabh.redis.command.zset;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.Type;
import com.prabh.redis.store.ZSetValue;
import com.prabh.redis.util.Numbers;

import java.io.IOException;
import java.util.List;

public class ZrangeCommand implements Command {

    @Override
    public String name() {
        return "zrange";
    }

    @Override
    public int arity() {
        return -4;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        // only WITHSCORES. BYSCORE / BYLEX / REV / LIMIT are real redis options we don't do,
        // so they get a syntax error rather than being ignored. options are checked first, like redis
        boolean withScores = false;
        for (int i = 4; i < args.size(); i++) {
            if (!ZsetReplies.is(args.get(i), "withscores")) {
                writer.writeError("ERR syntax error");
                return;
            }
            withScores = true;
        }
        Long start = Numbers.parseLong(args.get(2));
        Long stop = Numbers.parseLong(args.get(3));
        if (start == null || stop == null) {
            writer.writeError(Numbers.NOT_AN_INTEGER);
            return;
        }
        if (!(keyspace.get(new Key(args.get(1)), Type.ZSET) instanceof ZSetValue zset)) {
            writer.writeArray(List.of());
            return;
        }
        ZsetReplies.writeRange(writer, zset.range(start, stop), withScores);
    }
}
