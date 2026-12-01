package com.prabh.redis.replication;

import com.prabh.redis.admin.Stats;
import com.prabh.redis.command.CommandHandler;
import com.prabh.redis.command.CommandRegistry;
import com.prabh.redis.command.server.PsyncCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.StringValue;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReplicationMasterTest {

    private final Keyspace keyspace = new Keyspace();
    private final ReplicationMaster master = new ReplicationMaster(keyspace);
    private final ByteArrayOutputStream replies = new ByteArrayOutputStream();
    private final CommandHandler handler = new CommandHandler(new RespWriter(replies), keyspace,
            new CommandRegistry(List.of(new SetCommand(), new PsyncCommand(master))), new Stats(), null, master);

    private void run(String... args) throws IOException {
        handler.handle(java.util.Arrays.stream(args).map(String::getBytes).toList());
    }

    // whatever a feeder would put on the wire, captured until it has nothing more queued
    private static String drain(ReplicaFeeder feeder) throws Exception {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        Thread t = Thread.ofVirtual().start(() -> feeder.run(wire));
        Thread.sleep(100);
        feeder.stop();
        t.join();
        return wire.toString(StandardCharsets.ISO_8859_1);
    }

    private ReplicaFeeder syncUnderLock(String replid, long offset) {
        keyspace.lock().lock();
        try {
            return master.sync("r", replid, offset);
        } finally {
            keyspace.lock().unlock();
        }
    }

    // like redis: no replica yet, no stream - writes aren't encoded for nobody (RJ-51 profile)
    @Test
    void theStreamOnlyStartsWhenTheFirstReplicaArrives() throws Exception {
        assertEquals(40, master.replid().length());
        run("SET", "k", "v");
        assertEquals(0, master.offset());
        syncUnderLock("?", -1);
        run("SET", "k", "v");
        assertEquals(27, master.offset());   // *3\r\n$3\r\nSET\r\n$1\r\nk\r\n$1\r\nv\r\n
        run("SET", "k", "v", "NX");          // syntax error - nothing happened, nothing sent
        assertEquals(27, master.offset());
    }

    @Test
    void anUnknownReplicaGetsAFullResyncAtTheCurrentOffset() throws Exception {
        run("SET", "a", "1");
        keyspace.lock().lock();
        ReplicaFeeder feeder;
        try {
            feeder = master.sync("r", "?", -1);
        } finally {
            keyspace.lock().unlock();
        }
        run("SET", "b", "2");
        String wire = drain(feeder);
        // the first replica starts the stream, so its snapshot sits at offset 0
        assertTrue(wire.startsWith("+FULLRESYNC " + master.replid() + " 0\r\n$"), wire);
        // the snapshot (with a) comes first, then only what happened after it (b)
        assertTrue(wire.contains("RJDB"));
        assertTrue(wire.endsWith("*3\r\n$3\r\nSET\r\n$1\r\nb\r\n$1\r\n2\r\n"), wire);
        assertEquals(1, wire.split("SET", -1).length - 1);
    }

    @Test
    void aReplicaThatWasHereRecentlyGetsOnlyWhatItMissed() throws Exception {
        syncUnderLock("?", -1).stop();
        run("SET", "a", "1");
        long seen = master.offset();
        run("SET", "b", "2");
        keyspace.lock().lock();
        ReplicaFeeder feeder;
        try {
            feeder = master.sync("r", master.replid(), seen);
        } finally {
            keyspace.lock().unlock();
        }
        assertEquals("+CONTINUE " + master.replid() + "\r\n*3\r\n$3\r\nSET\r\n$1\r\nb\r\n$1\r\n2\r\n", drain(feeder));
    }

    @Test
    void aWrongReplidOrAnOffsetTooOldMeansFull() throws Exception {
        run("SET", "a", "1");
        keyspace.lock().lock();
        try {
            assertTrue(drain(master.sync("r", "someone-elses-history", 0)).startsWith("+FULLRESYNC"));
            byte[] big = new byte[ReplicationMaster.BACKLOG_BYTES + 10];
            keyspace.set(new Key("x".getBytes()), new StringValue(big));
            master.propagate(List.of(List.of("SET".getBytes(), "x".getBytes(), big)));
            assertTrue(drain(master.sync("r", master.replid(), 0)).startsWith("+FULLRESYNC"));
        } finally {
            keyspace.lock().unlock();
        }
    }

    @Test
    void psyncHandsTheConnectionOverInsteadOfReplying() throws Exception {
        run("PSYNC", "?", "-1");
        assertEquals(0, replies.size());
        ReplicaFeeder feeder = handler.takeHandOver();
        assertNotNull(feeder);
        assertEquals(1, master.replicas().size());
        assertNull(handler.takeHandOver());
        run("PSYNC", "?", "x");
        assertEquals("-ERR value is not an integer or out of range\r\n", replies.toString());
    }

    @Test
    void aReplicaThatWontKeepUpIsCutLoose() throws Exception {
        keyspace.lock().lock();
        ReplicaFeeder feeder;
        try {
            feeder = master.sync("slow", "?", -1);
            byte[] chunk = new byte[1 << 20];
            for (int i = 0; i < 70; i++) {
                master.propagate(List.of(List.of("SET".getBytes(), "k".getBytes(), chunk)));
            }
        } finally {
            keyspace.lock().unlock();
        }
        // run() returns straight away for a dropped feeder and removes it
        feeder.run(OutputStream.nullOutputStream());
        assertTrue(master.replicas().isEmpty());
    }
}
