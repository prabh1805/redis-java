package com.prabh.redis.command.generic;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;

import java.io.IOException;
import java.util.List;

public class DelCommand implements Command {

    @Override
    public String name() {
        return "del";
    }

    @Override
    public int arity() {
        return -2;
    }

    @Override
    public boolean isWrite() {
        return true;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        int deleted = 0;
        for (int i = 1; i < args.size(); i++) {
            if (keyspace.delete(new Key(args.get(i)))) {
                deleted++;
            }
        }
        writer.writeInteger(deleted);
    }
}
