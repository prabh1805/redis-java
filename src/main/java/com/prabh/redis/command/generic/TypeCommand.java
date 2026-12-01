package com.prabh.redis.command.generic;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.Value;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

public class TypeCommand implements Command {

    @Override
    public String name() {
        return "type";
    }

    @Override
    public int arity() {
        return 2;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        Value value = keyspace.get(new Key(args.get(1)));
        if (value == null) {
            writer.writeSimpleString("none");
            return;
        }
        // enum names are the redis names, just upper case
        writer.writeSimpleString(value.type().name().toLowerCase(Locale.ROOT));
    }
}
