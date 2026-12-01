package com.prabh.redis.command.set;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.SetValue;
import com.prabh.redis.store.Type;

import java.io.IOException;
import java.util.List;

public class SremCommand implements Command {

    @Override
    public String name() {
        return "srem";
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
        if (!(keyspace.get(key, Type.SET) instanceof SetValue set)) {
            writer.writeInteger(0);
            return;
        }
        int removed = 0;
        for (int i = 2; i < args.size(); i++) {
            if (set.remove(args.get(i))) {
                removed++;
            }
        }
        // empty set means no key, same as redis
        if (set.isEmpty()) {
            keyspace.delete(key);
        }
        writer.writeInteger(removed);
    }
}
