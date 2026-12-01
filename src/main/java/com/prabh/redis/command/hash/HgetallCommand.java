package com.prabh.redis.command.hash;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.HashValue;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.Type;

import java.io.IOException;
import java.util.List;

public class HgetallCommand implements Command {

    @Override
    public String name() {
        return "hgetall";
    }

    @Override
    public int arity() {
        return 2;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        if (keyspace.get(new Key(args.get(1)), Type.HASH) instanceof HashValue hash) {
            writer.writeArray(hash.fieldsAndValues());
            return;
        }
        writer.writeArray(List.of());
    }
}
