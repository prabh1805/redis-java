package com.prabh.redis.command.list;

import com.prabh.redis.command.Arguments;
import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.ListValue;
import com.prabh.redis.store.Type;

import java.io.IOException;
import java.util.List;

public class LrangeCommand implements Command {

    @Override
    public String name() {
        return "lrange";
    }

    @Override
    public int arity() {
        return 4;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        Long start = Arguments.parseLong(args.get(2));
        Long stop = Arguments.parseLong(args.get(3));
        if (start == null || stop == null) {
            writer.writeError(Arguments.NOT_AN_INTEGER);
            return;
        }
        if (!(keyspace.get(new Key(args.get(1)), Type.LIST) instanceof ListValue list)) {
            writer.writeArray(List.of());
            return;
        }
        writer.writeArray(list.range(start, stop));
    }
}
