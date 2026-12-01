package com.prabh.redis.command.server;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.replication.ReplicaFeeder;
import com.prabh.redis.replication.ReplicationMaster;
import com.prabh.redis.store.Keyspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

// ROLE, redis's shape. master: ["master", offset, [[ip, port, offset], ...]]
public class RoleCommand implements Command {

    private final ReplicationMaster master;

    public RoleCommand(ReplicationMaster master) {
        this.master = master;
    }

    @Override
    public String name() {
        return "role";
    }

    @Override
    public int arity() {
        return 1;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        writer.writeArrayHeader(3);
        writer.writeBulkString("master".getBytes(StandardCharsets.US_ASCII));
        writer.writeInteger(master.offset());
        List<ReplicaFeeder> replicas = master.replicas();
        writer.writeArrayHeader(replicas.size());
        for (ReplicaFeeder r : replicas) {
            writer.writeArrayHeader(3);
            writer.writeBulkString(r.address().getBytes(StandardCharsets.US_ASCII));
            writer.writeBulkString("0".getBytes(StandardCharsets.US_ASCII));
            writer.writeBulkString(Long.toString(r.sentOffset()).getBytes(StandardCharsets.US_ASCII));
        }
    }
}
