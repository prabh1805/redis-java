package com.prabh.redis.command.generic;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.util.Glob;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

// KEYS pattern: every matching key, in one go, while every other client waits. here because redis
// has it and because it's the thing SCAN exists to avoid - RJ-39 measures the difference
public class KeysCommand implements Command {

    @Override
    public String name() {
        return "keys";
    }

    @Override
    public int arity() {
        return 2;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        byte[] pattern = args.get(1);
        List<byte[]> found = new ArrayList<>();
        keyspace.scan(0, Integer.MAX_VALUE, (key, value) -> {
            if (Glob.matchesAll(pattern) || Glob.matches(pattern, key.bytes())) {
                found.add(key.bytes());
            }
        });
        writer.writeArray(found);
    }
}
