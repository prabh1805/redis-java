package com.prabh.redis.command.set;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.SetValue;
import com.prabh.redis.store.Type;

import java.io.IOException;
import java.util.List;

public class SismemberCommand implements Command {

    @Override
    public String name() {
        return "sismember";
    }

    @Override
    public int arity() {
        return 3;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        if (keyspace.get(new Key(args.get(1)), Type.SET) instanceof SetValue set && set.contains(args.get(2))) {
            writer.writeInteger(1);
            return;
        }
        writer.writeInteger(0);
    }
}
