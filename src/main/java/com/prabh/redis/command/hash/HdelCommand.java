package com.prabh.redis.command.hash;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.HashValue;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.Type;

import java.io.IOException;
import java.util.List;

public class HdelCommand implements Command {

    @Override
    public String name() {
        return "hdel";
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
        if (!(keyspace.get(key, Type.HASH) instanceof HashValue hash)) {
            writer.writeInteger(0);
            return;
        }
        int removed = 0;
        for (int i = 2; i < args.size(); i++) {
            if (hash.remove(args.get(i))) {
                removed++;
            }
        }
        // last field gone means the key goes too
        if (hash.isEmpty()) {
            keyspace.delete(key);
        }
        writer.writeInteger(removed);
    }
}
