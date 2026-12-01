package com.prabh.redis.command.server;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.replication.HandOver;
import com.prabh.redis.replication.ReplicationMaster;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.util.Numbers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

// PSYNC <replid> <offset> - "?" and -1 for a replica with nothing. the reply goes out through the
// feeder, not the normal writer, because from here the connection belongs to replication
public class PsyncCommand implements Command {

    private final ReplicationMaster master;

    public PsyncCommand(ReplicationMaster master) {
        this.master = master;
    }

    @Override
    public String name() {
        return "psync";
    }

    @Override
    public int arity() {
        return -3;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        // a replica only applies its master's stream, it doesn't pass it on
        if (master.isReplica()) {
            writer.writeError("ERR this server is a replica - replicas of replicas aren't supported");
            return;
        }
        Long offset = Numbers.parseLong(args.get(2));
        if (offset == null) {
            writer.writeError(Numbers.NOT_AN_INTEGER);
            return;
        }
        String replid = new String(args.get(1), StandardCharsets.ISO_8859_1);
        throw new HandOver(master.sync("replica", replid, offset));
    }
}
