package com.prabh.redis.command;

import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;

import java.io.IOException;
import java.util.List;

public interface Command {
    String name();

    int arity();

    void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException;
}
