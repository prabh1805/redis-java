package com.prabh.redis.persistence;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

// the append-only file. every write that ran goes on the end, as RESP, before its client hears back.
//
// group commit, like redis gets from its event loop: append() only copies the command into a buffer
// (fast, done under the keyspace lock) and hands back a position. the client then calls
// waitFor(position) after the keyspace lock is released. whoever gets there first writes out
// everything buffered so far in one write + one fsync, and everyone it covered goes free at once.
// one fsync per command under the lock gave 365 SET/s with fsync always; redis gets ~7k
public class Aof implements Closeable {

    // how often the OS is told to put it on the disk for real
    public enum Fsync {
        ALWAYS,   // before every reply. lose nothing, pay a disk flush per batch
        EVERYSEC, // once a second on a background thread. a crash of the machine loses up to ~1s
        NO        // never - the OS writes it back when it likes
    }

    private final Path path;
    private final Fsync fsync;
    private final FileOutputStream file;
    private final FileChannel channel;
    private final ScheduledExecutorService syncer;

    // commands appended but not yet written. guarded by bufferLock, which is only ever held briefly
    private final ReentrantLock bufferLock = new ReentrantLock();
    private ByteArrayOutputStream pending = new ByteArrayOutputStream();
    private long appended;

    // one writer at a time. `durable` = how far the file is written (and fsynced, for ALWAYS)
    private final ReentrantLock writeLock = new ReentrantLock();
    private volatile long durable;

    public Aof(Path path, Fsync fsync) throws IOException {
        this.path = path;
        this.fsync = fsync;
        this.file = new FileOutputStream(path.toFile(), true);
        this.channel = file.getChannel();
        this.syncer = fsync == Fsync.EVERYSEC ? Executors.newSingleThreadScheduledExecutor(
                r -> Thread.ofPlatform().daemon().name("aof-fsync").unstarted(r)) : null;
        if (syncer != null) {
            syncer.scheduleAtFixedRate(this::syncQuietly, 1, 1, TimeUnit.SECONDS);
        }
    }

    public Path path() {
        return path;
    }

    public Fsync fsync() {
        return fsync;
    }

    // called under the keyspace lock, so commands land in the order they ran. returns the position
    // to hand to waitFor
    public long append(List<List<byte[]>> commands) {
        bufferLock.lock();
        try {
            for (List<byte[]> command : commands) {
                pending.writeBytes(encode(command));
            }
            appended += pendingSizeDelta(commands);
            return appended;
        } finally {
            bufferLock.unlock();
        }
    }

    // blocks until everything up to `position` is in the OS (and on disk, for ALWAYS). after this a
    // kill -9 of the process can't lose it; only the machine going down can, which is what the
    // fsync policy decides
    public void waitFor(long position) throws IOException {
        if (position <= durable) {
            return;
        }
        writeLock.lock();
        try {
            // somebody else's batch may already have covered us while we queued
            if (position <= durable) {
                return;
            }
            byte[] batch;
            long upTo;
            bufferLock.lock();
            try {
                batch = pending.toByteArray();
                pending = new ByteArrayOutputStream();
                upTo = appended;
            } finally {
                bufferLock.unlock();
            }
            file.write(batch);
            if (fsync == Fsync.ALWAYS) {
                channel.force(false);
            }
            durable = upTo;
        } finally {
            writeLock.unlock();
        }
    }

    private static long pendingSizeDelta(List<List<byte[]>> commands) {
        long size = 0;
        for (List<byte[]> command : commands) {
            size += encodedLength(command);
        }
        return size;
    }

    static long encodedLength(List<byte[]> command) {
        long size = 3 + Integer.toString(command.size()).length();
        for (byte[] arg : command) {
            size += 5 + Integer.toString(arg.length).length() + arg.length;
        }
        return size;
    }

    public static byte[] encode(List<byte[]> command) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        buf.writeBytes(("*" + command.size() + "\r\n").getBytes(StandardCharsets.US_ASCII));
        for (byte[] arg : command) {
            buf.writeBytes(("$" + arg.length + "\r\n").getBytes(StandardCharsets.US_ASCII));
            buf.writeBytes(arg);
            buf.writeBytes(new byte[]{'\r', '\n'});
        }
        return buf.toByteArray();
    }

    private void syncQuietly() {
        try {
            channel.force(false);
        } catch (IOException e) {
            System.err.println("aof: background fsync failed: " + e.getMessage());
        }
    }

    @Override
    public void close() throws IOException {
        if (syncer != null) {
            syncer.shutdownNow();
        }
        waitFor(appended);
        channel.force(false);
        file.close();
    }
}
