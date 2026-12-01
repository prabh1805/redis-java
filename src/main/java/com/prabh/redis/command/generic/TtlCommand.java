package com.prabh.redis.command.generic;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;

import java.io.IOException;
import java.util.List;

public class TtlCommand implements Command {

    @Override
    public String name() {
        return "ttl";
    }

    @Override
    public int arity() {
        return 2;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        Key key = new Key(args.get(1));
        if (!keyspace.exists(key)) {
            writer.writeInteger(-2);
            return;
        }
        Long deadline = keyspace.expiry(key);
        if (deadline == null) {
            writer.writeInteger(-1);
            return;
        }
        // redis rounds to the nearest second, so 9.6s left shows as 10
        long ms = Math.max(deadline - keyspace.now(), 0);
        writer.writeInteger((ms + 500) / 1000);
    }
}
