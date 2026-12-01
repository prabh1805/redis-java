package com.prabh.redis.command.hash;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.HashValue;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.Type;

import java.io.IOException;
import java.util.List;

public class HsetCommand implements Command {

    @Override
    public String name() {
        return "hset";
    }

    @Override
    public int arity() {
        return -4;
    }

    @Override
    public boolean isWrite() {
        return true;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        // fields and values come in pairs - a dangling field is an arity error in redis
        if (args.size() % 2 != 0) {
            writer.writeError("ERR wrong number of arguments for 'hset' command");
            return;
        }
        Key key = new Key(args.get(1));
        HashValue hash = keyspace.get(key, Type.HASH) instanceof HashValue existing ? existing : new HashValue();
        int added = 0;
        for (int i = 2; i < args.size(); i += 2) {
            if (hash.put(args.get(i), args.get(i + 1))) {
                added++;
            }
        }
        keyspace.set(key, hash);
        writer.writeInteger(added);
    }
}
