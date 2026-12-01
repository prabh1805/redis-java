package com.prabh.redis.command.server;

import com.prabh.redis.command.Command;
import com.prabh.redis.persistence.SnapshotSaver;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class BgsaveCommand implements Command {

    private final SnapshotSaver saver;

    public BgsaveCommand(SnapshotSaver saver) {
        this.saver = saver;
    }

    @Override
    public String name() {
        return "bgsave";
    }

    @Override
    public int arity() {
        return -1;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        // SCHEDULE means "start once the AOF rewrite is done" in redis. we have no fork to wait
        // for, so it just starts. anything else is a syntax error, as in redis
        if (args.size() > 2 || (args.size() == 2
                && !new String(args.get(1), StandardCharsets.ISO_8859_1).equalsIgnoreCase("schedule"))) {
            writer.writeError("ERR syntax error");
            return;
        }
        if (!saver.startBackground()) {
            writer.writeError("ERR Background save already in progress");
            return;
        }
        writer.writeSimpleString("Background saving started");
    }
}
