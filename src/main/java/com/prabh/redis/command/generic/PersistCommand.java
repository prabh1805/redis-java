package com.prabh.redis.command.generic;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;

import java.io.IOException;
import java.util.List;

public class PersistCommand implements Command {

    @Override
    public String name() {
        return "persist";
    }

    @Override
    public int arity() {
        return 2;
    }

    @Override
    public boolean isWrite() {
        return true;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        writer.writeInteger(keyspace.persist(new Key(args.get(1))) ? 1 : 0);
    }
}
