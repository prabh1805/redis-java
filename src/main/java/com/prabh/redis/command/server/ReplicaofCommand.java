package com.prabh.redis.command.server;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.replication.ReplicaLink;
import com.prabh.redis.replication.ReplicationMaster;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.util.Numbers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.BiFunction;

// REPLICAOF host port / REPLICAOF NO ONE. replies and errors as redis words them
public class ReplicaofCommand implements Command {

    private final ReplicationMaster master;
    private final BiFunction<String, Integer, ReplicaLink> newLink;

    public ReplicaofCommand(ReplicationMaster master, BiFunction<String, Integer, ReplicaLink> newLink) {
        this.master = master;
        this.newLink = newLink;
    }

    @Override
    public String name() {
        return "replicaof";
    }

    @Override
    public int arity() {
        return 3;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        String host = new String(args.get(1), StandardCharsets.ISO_8859_1);
        String portText = new String(args.get(2), StandardCharsets.ISO_8859_1);
        if (host.equalsIgnoreCase("no") && portText.equalsIgnoreCase("one")) {
            master.stopFollowing();
            writer.writeSimpleString("OK");
            return;
        }
        Long port = Numbers.parseLong(args.get(2));
        if (port == null || port < 0 || port > 65535) {
            writer.writeError("ERR Invalid master port");
            return;
        }
        ReplicaLink current = master.link();
        if (current != null && current.host().equals(host) && current.port() == port) {
            writer.writeSimpleString("OK Already connected to specified master");
            return;
        }
        master.follow(newLink.apply(host, port.intValue()));
        writer.writeSimpleString("OK");
    }
}
