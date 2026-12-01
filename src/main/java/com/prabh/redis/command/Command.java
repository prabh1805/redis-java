package com.prabh.redis.command;

import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;

import java.io.IOException;
import java.util.List;

public interface Command {
    String name();

    int arity();

    void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException;

    // commands that change data say so - they're the ones that go into the AOF
    default boolean isWrite() {
        return false;
    }

    // what goes into the log for this call, worked out right after it ran (lock still held).
    // most commands log themselves as sent; ones with relative times log absolute ones so a replay
    // next week doesn't hand the keys a fresh TTL
    default List<List<byte[]>> toLog(List<byte[]> args, Keyspace keyspace) {
        return List.of(args);
    }
}
