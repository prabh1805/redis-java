package com.prabh.redis.command;

import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.WrongTypeException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

public class CommandHandler {
    // redis only echoes back this much of an unknown command
    private static final int QUOTE_LIMIT = 128;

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
            respWriter.writeError(unknownCommandError(command));
        } else if (arityMatches(command.size(), cmd.arity())) {
            execute(cmd, command);
        } else {
            respWriter.writeError("ERR wrong number of arguments for '" + name + "' command");
        }
        respWriter.flush();
    }

    private void execute(Command cmd, List<byte[]> command) throws IOException {
        keyspace.lock().lock();
        try {
            cmd.execute(command, keyspace, respWriter);
        } catch (WrongTypeException e) {
            respWriter.writeError(e.getMessage());
        } finally {
            keyspace.lock().unlock();
        }
    }

    private static boolean arityMatches(int size, int arity) {
        return arity >= 0 ? size == arity : size >= -arity;
    }

    // copied from what real redis sends: name as typed, then args until ~128 bytes are used up
    private static byte[] unknownCommandError(List<byte[]> command) {
        ByteArrayOutputStream msg = new ByteArrayOutputStream();
        msg.writeBytes("ERR unknown command '".getBytes(StandardCharsets.US_ASCII));
        writeQuoted(msg, command.get(0), QUOTE_LIMIT);
        msg.write('\'');
        if (command.size() == 1) {
            return msg.toByteArray();
        }
        msg.writeBytes(", with args beginning with: ".getBytes(StandardCharsets.US_ASCII));
        ByteArrayOutputStream quotedArgs = new ByteArrayOutputStream();
        for (int i = 1; i < command.size() && quotedArgs.size() < QUOTE_LIMIT; i++) {
            quotedArgs.write('\'');
            writeQuoted(quotedArgs, command.get(i), QUOTE_LIMIT - quotedArgs.size() + 1);
            quotedArgs.writeBytes(new byte[]{'\'', ' '});
        }
        msg.writeBytes(quotedArgs.toByteArray());
        return msg.toByteArray();
    }

    // redis stops at a NUL (it's a C string there) and swaps CR/LF for spaces
    private static void writeQuoted(ByteArrayOutputStream out, byte[] bytes, int limit) {
        for (int i = 0; i < bytes.length && i < limit; i++) {
            byte b = bytes[i];
            if (b == 0) {
                return;
            }
            out.write(b == '\r' || b == '\n' ? ' ' : b);
        }
    }
}
