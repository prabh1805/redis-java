package com.prabh.redis.command.connection;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;

import java.io.IOException;
import java.util.List;

public class PingCommand implements Command {

    @Override
    public String name() {
        return "ping";
    }

    @Override
    public int arity() {
        return -1;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        // Redis declares -1 but still rejects more than one message argument.
        if (args.size() > 2) {
            writer.writeError("ERR wrong number of arguments for 'ping' command");
            return;
        }
        if (args.size() == 2) {
            writer.writeBulkString(args.get(1));
            return;
        }
        writer.writeSimpleString("PONG");
    }
}
