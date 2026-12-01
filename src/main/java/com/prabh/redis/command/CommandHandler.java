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
    // Real Redis quotes at most this many bytes of the name, and of the arguments, in an unknown-command error.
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
        try {
            cmd.execute(command, keyspace, respWriter);
        } catch (WrongTypeException e) {
            respWriter.writeError(e.getMessage());
        }
    }

    private static boolean arityMatches(int size, int arity) {
        return arity >= 0 ? size == arity : size >= -arity;
    }

    /**
     * Byte-for-byte what real Redis sends: the name as typed (not lowercased), then the
     * arguments quoted one by one while fewer than 128 bytes of them have been written,
     * each cut to the room left.
     */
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

    /**
     * Copies at most {@code limit} bytes, stopping at a NUL as C's %.*s does, and turns CR and LF
     * into spaces so the error stays on one line.
     */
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
