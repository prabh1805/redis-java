package com.prabh.redis.command;

import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

public class CommandHandler {
    private final RespWriter respWriter;
    private final Keyspace keyspace;
    private final CommandRegistry registry;

    public CommandHandler(RespWriter respWriter, Keyspace keyspace, CommandRegistry registry) {
        this.respWriter = respWriter;
        this.keyspace = keyspace;
        this.registry = registry;
    }

    public void handle(List<byte[]> command) throws IOException {
        if (command.isEmpty()) {
            return;
        }
        String name = new String(command.get(0), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
        Command cmd = registry.get(name);
        if (cmd == null) {
            respWriter.writeError("ERR unknown command");
        } else if (arityMatches(command.size(), cmd.arity())) {
            cmd.execute(command, keyspace, respWriter);
        } else {
            respWriter.writeError("ERR wrong number of arguments for '" + name + "' command");
        }
        respWriter.flush();
    }

    private static boolean arityMatches(int size, int arity) {
        return arity >= 0 ? size == arity : size >= -arity;
    }
}
