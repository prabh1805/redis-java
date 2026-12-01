package com.prabh.redis.command;

import com.prabh.redis.admin.Stats;
import com.prabh.redis.persistence.Aof;
import com.prabh.redis.replication.HandOver;
import com.prabh.redis.replication.ReplicaFeeder;
import com.prabh.redis.replication.ReplicationMaster;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.WrongTypeException;
import com.prabh.redis.util.ErrorText;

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
    private final Stats stats;
    // null when appendonly is off or while replaying
    private final Aof aof;
    private long aofPosition = -1;
    private boolean deferAofWait;
    private final ReplicationMaster master;
    private ReplicaFeeder handOver;

    public CommandHandler(RespWriter respWriter, Keyspace keyspace, CommandRegistry registry) {
        this(respWriter, keyspace, registry, new Stats(), null);
    }

    public CommandHandler(RespWriter respWriter, Keyspace keyspace, CommandRegistry registry, Stats stats) {
        this(respWriter, keyspace, registry, stats, null);
    }

    public CommandHandler(RespWriter respWriter, Keyspace keyspace, CommandRegistry registry, Stats stats, Aof aof) {
        this(respWriter, keyspace, registry, stats, aof, null);
    }

    public CommandHandler(RespWriter respWriter, Keyspace keyspace, CommandRegistry registry, Stats stats, Aof aof,
                          ReplicationMaster master) {
        this.master = master;
        this.respWriter = respWriter;
        this.keyspace = keyspace;
        this.registry = registry;
        this.stats = stats;
        this.aof = aof;
    }

    public void handle(List<byte[]> command) throws IOException {
        if (command.isEmpty()) {
            return;
        }
        stats.commandProcessed();
        String name = new String(command.get(0), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
        Command cmd = registry.get(name);
        if (cmd == null) {
            respWriter.writeError(unknownCommandError(command));
        } else if (!arityMatches(command.size(), cmd.arity())) {
            respWriter.writeError("ERR wrong number of arguments for '" + name + "' command");
        } else if (cmd.isWrite() && master != null && master.isReplica()) {
            respWriter.writeError("READONLY You can't write against a read only replica.");
        } else {
            execute(cmd, command);
            if (aofPosition >= 0 && !deferAofWait) {
                // wait for disk outside the lock
                aof.waitFor(aofPosition);
                aofPosition = -1;
            }
        }
        respWriter.flush();
    }

    // event loop collects positions and waits once per batch
    public void deferAofWaits() {
        deferAofWait = true;
    }

    public ReplicaFeeder takeHandOver() {
        ReplicaFeeder feeder = handOver;
        handOver = null;
        return feeder;
    }

    public long takeAofPosition() {
        long position = aofPosition;
        aofPosition = -1;
        return position;
    }

    private void execute(Command cmd, List<byte[]> command) throws IOException {
        keyspace.lock().lock();
        try {
            long errorsBefore = respWriter.errorsWritten();
            cmd.execute(command, keyspace, respWriter);
            // errors changed nothing, so they're not logged or replicated
            if ((aof != null || master != null) && cmd.isWrite() && respWriter.errorsWritten() == errorsBefore) {
                List<List<byte[]>> entries = cmd.toLog(command, keyspace);
                if (aof != null) {
                    aofPosition = aof.append(entries);
                }
                if (master != null) {
                    master.propagate(entries);
                }
            }
        } catch (WrongTypeException e) {
            respWriter.writeError(e.getMessage());
        } catch (HandOver h) {
            handOver = h.feeder();
        } finally {
            keyspace.lock().unlock();
        }
    }

    private static boolean arityMatches(int size, int arity) {
        return arity >= 0 ? size == arity : size >= -arity;
    }

    // same text as real redis, args cut off around 128 bytes
    private static byte[] unknownCommandError(List<byte[]> command) {
        ByteArrayOutputStream msg = new ByteArrayOutputStream();
        msg.writeBytes("ERR unknown command '".getBytes(StandardCharsets.US_ASCII));
        ErrorText.appendClientBytes(msg, command.get(0), QUOTE_LIMIT);
        msg.write('\'');
        if (command.size() == 1) {
            return msg.toByteArray();
        }
        msg.writeBytes(", with args beginning with: ".getBytes(StandardCharsets.US_ASCII));
        ByteArrayOutputStream quotedArgs = new ByteArrayOutputStream();
        for (int i = 1; i < command.size() && quotedArgs.size() < QUOTE_LIMIT; i++) {
            quotedArgs.write('\'');
            ErrorText.appendClientBytes(quotedArgs, command.get(i), QUOTE_LIMIT - quotedArgs.size() + 1);
            quotedArgs.writeBytes(new byte[]{'\'', ' '});
        }
        msg.writeBytes(quotedArgs.toByteArray());
        return msg.toByteArray();
    }
}
