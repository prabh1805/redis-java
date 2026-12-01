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

public class ZaddCommand implements Command {

    // real redis takes these. we don't, so say so instead of trying to read "NX" as a score
    private static final List<String> UNSUPPORTED_FLAGS = List.of("nx", "xx", "gt", "lt", "ch", "incr");

    @Override
    public String name() {
        return "zadd";
    }

    @Override
    public int arity() {
        return -4;
    }

    @Override
    public boolean isWrite() {
        return true;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        for (String flag : UNSUPPORTED_FLAGS) {
            if (ZsetReplies.is(args.get(2), flag)) {
                writer.writeError("ERR syntax error");
                return;
            }
        }
        if (args.size() % 2 != 0) {
            writer.writeError("ERR syntax error");
            return;
        }
        // every score gets checked before anything is added, so a bad one adds nothing
        double[] scores = new double[(args.size() - 2) / 2];
        for (int i = 0; i < scores.length; i++) {
            Double score = Numbers.parseScore(args.get(2 + i * 2));
            if (score == null) {
                writer.writeError(Numbers.NOT_A_FLOAT);
                return;
            }
            scores[i] = score;
        }
        Key key = new Key(args.get(1));
        ZSetValue zset = keyspace.get(key, Type.ZSET) instanceof ZSetValue existing ? existing : new ZSetValue();
        int added = 0;
        for (int i = 0; i < scores.length; i++) {
            if (zset.add(args.get(3 + i * 2), scores[i])) {
                added++;
            }
        }
        keyspace.set(key, zset);
        writer.writeInteger(added);
    }
}
