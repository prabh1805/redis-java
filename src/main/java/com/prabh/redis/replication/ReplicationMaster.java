package com.prabh.redis.replication;

import com.prabh.redis.persistence.Aof;
import com.prabh.redis.persistence.Snapshot;
import com.prabh.redis.store.Keyspace;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

// the master's half of replication. every write that went through is appended to one stream - the
// same entries the AOF gets, absolute TTLs and all - and copied to each replica. the stream has an
// id (replid) and a byte offset, and the last 1MB is kept so a reconnecting replica can catch up
// without a full resync. propagate() and sync() are called under the keyspace lock, which is what
// keeps a snapshot and the offset it was taken at in step
public final class ReplicationMaster {
    static final int BACKLOG_BYTES = 1024 * 1024;

    private String replid = newReplid();
    private long offset;
    // like redis, the stream and its backlog only start when the first replica turns up. before
    // that every write was being encoded for nobody - 15% of the CPU in the RJ-51 profile
    private boolean streaming;
    private final Backlog backlog = new Backlog(BACKLOG_BYTES);
    private final List<ReplicaFeeder> replicas = new CopyOnWriteArrayList<>();
    private final Keyspace keyspace;
    // set while this server is itself a replica: then clients can only read
    private volatile ReplicaLink link;

    public ReplicationMaster(Keyspace keyspace) {
        this.keyspace = keyspace;
    }

    static String newReplid() {
        byte[] b = new byte[20];
        new SecureRandom().nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    public String replid() {
        return replid;
    }

    public long offset() {
        return offset;
    }

    public List<ReplicaFeeder> replicas() {
        return replicas;
    }

    // a write went through. caller holds the keyspace lock
    public void propagate(List<List<byte[]>> entries) {
        if (entries.isEmpty() || !streaming) {
            return;
        }
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        for (List<byte[]> entry : entries) {
            buf.writeBytes(Aof.encode(entry));
        }
        byte[] bytes = buf.toByteArray();
        backlog.append(bytes);
        offset += bytes.length;
        for (ReplicaFeeder replica : replicas) {
            replica.queueStream(bytes);
        }
    }

    // PSYNC <replid> <offset>. caller holds the keyspace lock. partial when the replica is on our
    // stream and everything it's missing is still in the backlog, full otherwise. the returned
    // feeder already has the opening reply queued and is registered, so nothing written after this
    // can slip past it
    public ReplicaFeeder sync(String address, String askedReplid, long askedOffset) {
        streaming = true;
        byte[] missed = askedReplid.equals(replid) ? backlog.from(askedOffset) : null;
        ReplicaFeeder feeder;
        if (missed != null) {
            feeder = new ReplicaFeeder(this, address, askedOffset);
            feeder.queueHandshake(("+CONTINUE " + replid + "\r\n").getBytes(StandardCharsets.US_ASCII));
            feeder.queueStream(missed);
            System.out.printf("replication: %s partial resync from offset %d (%d bytes)%n", address, askedOffset, missed.length);
        } else {
            long start = System.nanoTime();
            byte[] snapshot = Snapshot.serialize(keyspace);
            feeder = new ReplicaFeeder(this, address, offset);
            feeder.queueHandshake(("+FULLRESYNC " + replid + " " + offset + "\r\n$" + snapshot.length + "\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            feeder.queueHandshake(snapshot);
            System.out.printf("replication: %s full resync, snapshot of %d keys (%d KB) taken in %d ms%n",
                    address, keyspace.size(), snapshot.length / 1024, (System.nanoTime() - start) / 1_000_000);
        }
        replicas.add(feeder);
        return feeder;
    }

    void detach(ReplicaFeeder feeder) {
        if (replicas.remove(feeder)) {
            System.out.println("replication: a replica disconnected");
        }
    }

    public boolean isReplica() {
        return link != null;
    }

    public ReplicaLink link() {
        return link;
    }

    // REPLICAOF host port. stops following anyone else first
    public void follow(ReplicaLink newLink) {
        ReplicaLink old = link;
        if (old != null) {
            old.stop();
        }
        for (ReplicaFeeder r : replicas) {
            r.stop();
        }
        link = newLink;
        newLink.start();
    }

    // REPLICAOF NO ONE: keep the data, stop following, start a history of our own
    public void stopFollowing() {
        ReplicaLink old = link;
        link = null;
        if (old != null) {
            old.stop();
            startNewHistory();
        }
    }

    // becoming a master again after being a replica (REPLICAOF NO ONE): a new history starts here
    public void startNewHistory() {
        for (ReplicaFeeder r : replicas) {
            r.stop();
        }
        replid = newReplid();
    }
}
