package com.prabh.redis.command.list;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.ListValue;
import com.prabh.redis.store.Type;

import java.io.IOException;
import java.util.List;

public class RpushCommand implements Command {

    @Override
    public String name() {
        return "rpush";
    }

    @Override
    public int arity() {
        return -3;
    }

    @Override
    public boolean isWrite() {
        return true;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        Key key = new Key(args.get(1));
        ListValue list = keyspace.get(key, Type.LIST) instanceof ListValue existing ? existing : new ListValue();
        for (int i = 2; i < args.size(); i++) {
            list.pushRight(args.get(i));
        }
        keyspace.set(key, list);
        writer.writeInteger(list.size());
    }
}
