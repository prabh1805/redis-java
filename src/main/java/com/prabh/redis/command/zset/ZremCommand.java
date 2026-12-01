package com.prabh.redis.command.zset;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.Type;
import com.prabh.redis.store.ZSetValue;

import java.io.IOException;
import java.util.List;

public class ZremCommand implements Command {

    @Override
    public String name() {
        return "zrem";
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
        Key key = new Key(args.get(1));
        if (!(keyspace.get(key, Type.ZSET) instanceof ZSetValue zset)) {
            writer.writeInteger(0);
            return;
        }
        int removed = 0;
        for (int i = 2; i < args.size(); i++) {
            if (zset.remove(args.get(i))) {
                removed++;
            }
        }
        if (zset.isEmpty()) {
            keyspace.delete(key);
        }
        writer.writeInteger(removed);
    }
}
