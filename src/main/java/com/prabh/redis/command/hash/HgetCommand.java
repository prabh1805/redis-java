package com.prabh.redis.command.hash;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.HashValue;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.Type;

import java.io.IOException;
import java.util.List;

public class HgetCommand implements Command {

    @Override
    public String name() {
        return "hget";
    }

    @Override
    public int arity() {
        return 3;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        if (!(keyspace.get(new Key(args.get(1)), Type.HASH) instanceof HashValue hash)) {
            writer.writeNull();
            return;
        }
        byte[] value = hash.get(args.get(2));
        if (value == null) {
            writer.writeNull();
            return;
        }
        writer.writeBulkString(value);
    }
}
