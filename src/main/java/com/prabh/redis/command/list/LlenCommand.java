package com.prabh.redis.command.list;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.ListValue;
import com.prabh.redis.store.Type;

import java.io.IOException;
import java.util.List;

public class LlenCommand implements Command {

    @Override
    public String name() {
        return "llen";
    }

    @Override
    public int arity() {
        return 2;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        if (keyspace.get(new Key(args.get(1)), Type.LIST) instanceof ListValue list) {
            writer.writeInteger(list.size());
            return;
        }
        writer.writeInteger(0);
    }
}
