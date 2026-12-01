package com.prabh.redis.command.list;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.ListValue;
import com.prabh.redis.store.Type;
import com.prabh.redis.util.Numbers;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class RpopCommand implements Command {

    @Override
    public String name() {
        return "rpop";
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
        // arity is -2 but only one optional count is allowed
        if (args.size() > 3) {
            writer.writeError("ERR wrong number of arguments for 'rpop' command");
            return;
        }
        Long count = null;
        if (args.size() == 3) {
            count = Numbers.parseLong(args.get(2));
            if (count == null || count < 0) {
                writer.writeError("ERR value is out of range, must be positive");
                return;
            }
        }
        Key key = new Key(args.get(1));
        if (!(keyspace.get(key, Type.LIST) instanceof ListValue list)) {
            // with a count redis answers a missing key with a null array, not a null string
            if (count == null) {
                writer.writeNull();
                return;
            }
            writer.writeNullArray();
            return;
        }
        if (count == null) {
            writer.writeBulkString(list.popRight());
            deleteIfEmpty(keyspace, key, list);
            return;
        }
        List<byte[]> popped = new ArrayList<>((int) Math.min(count, list.size()));
        while (popped.size() < count && !list.isEmpty()) {
            popped.add(list.popRight());
        }
        deleteIfEmpty(keyspace, key, list);
        writer.writeArray(popped);
    }

    // redis never keeps an empty list around
    private static void deleteIfEmpty(Keyspace keyspace, Key key, ListValue list) {
        if (list.isEmpty()) {
            keyspace.delete(key);
        }
    }
}
