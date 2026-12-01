package com.prabh.redis.command.generic;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;

import java.io.IOException;
import java.util.List;

public class ExistsCommand implements Command {

    @Override
    public String name() {
        return "exists";
    }

    @Override
    public int arity() {
        return -2;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        int count = 0;
        for (int i = 1; i < args.size(); i++) {
            if (keyspace.exists(new Key(args.get(i)))) {
                count++;
            }
        }
        writer.writeInteger(count);
    }
}
