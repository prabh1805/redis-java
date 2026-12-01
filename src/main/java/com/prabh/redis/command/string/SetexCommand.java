package com.prabh.redis.command.string;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.StringValue;
import com.prabh.redis.util.Numbers;

import java.io.IOException;
import java.util.List;

public class SetexCommand implements Command {

    private static final String INVALID_TIME = "ERR invalid expire time in 'setex' command";

    @Override
    public String name() {
        return "setex";
    }

    @Override
    public int arity() {
        return 4;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        Long seconds = Numbers.parseLong(args.get(2));
        if (seconds == null) {
            writer.writeError(Numbers.NOT_AN_INTEGER);
            return;
        }
        if (seconds <= 0 || seconds > Long.MAX_VALUE / 1000) {
            writer.writeError(INVALID_TIME);
            return;
        }
        long now = keyspace.now();
        // no overflow check on the add, same as redis 8: a huge value wraps negative,
        // counts as already expired, and the key is simply gone
        long deadline = now + seconds * 1000;
        Key key = new Key(args.get(1));
        if (deadline <= now) {
            keyspace.delete(key);
            writer.writeSimpleString("OK");
            return;
        }
        keyspace.set(key, new StringValue(args.get(3)));
        keyspace.setExpiry(key, deadline);
        writer.writeSimpleString("OK");
    }
}
