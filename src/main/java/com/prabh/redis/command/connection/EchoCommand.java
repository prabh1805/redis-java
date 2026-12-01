package com.prabh.redis.command.connection;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;

import java.io.IOException;
import java.util.List;

public class EchoCommand implements Command {

    @Override
    public String name() {
        return "echo";
    }

    @Override
    public int arity() {
        return 2;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        writer.writeBulkString(args.get(1));
    }
}
