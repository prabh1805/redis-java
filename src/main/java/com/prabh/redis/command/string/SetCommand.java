package com.prabh.redis.command.string;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.StringValue;

import java.io.IOException;
import java.util.List;

public class SetCommand implements Command {

    @Override
    public String name() {
        return "set";
    }

    @Override
    public int arity() {
        return -3;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        if (args.size() == 3) {
            keyspace.set(new Key(args.get(1)), new StringValue(args.get(2)));
            writer.writeSimpleString("OK");
        }else{
            writer.writeError("ERR syntax error");
        }
    }
}
