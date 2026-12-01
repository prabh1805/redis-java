package com.prabh.redis.command.zset;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.Type;
import com.prabh.redis.store.ZSetValue;
import com.prabh.redis.util.Numbers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class ZscoreCommand implements Command {

    @Override
    public String name() {
        return "zscore";
    }

    @Override
    public int arity() {
        return 3;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        if (!(keyspace.get(new Key(args.get(1)), Type.ZSET) instanceof ZSetValue zset)) {
            writer.writeNull();
            return;
        }
        Double score = zset.score(args.get(2));
        if (score == null) {
            writer.writeNull();
            return;
        }
        writer.writeBulkString(Numbers.formatScore(score).getBytes(StandardCharsets.US_ASCII));
    }
}
