package com.prabh.redis.persistence;

import com.prabh.redis.protocol.RespWriter;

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
    // swapped for the new file when a rewrite finishes
    private FileOutputStream file;
    private FileChannel channel;
    private final ScheduledExecutorService syncer;

    // commands appended but not yet written. guarded by bufferLock, which is only ever held briefly
    private final ReentrantLock bufferLock = new ReentrantLock();
    private ByteArrayOutputStream pending = new ByteArrayOutputStream();
    private long appended;
    // while a rewrite runs, every append is also copied here, to go on the end of the new file
    private ByteArrayOutputStream rewriteBuffer;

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
                byte[] encoded = encode(command);
                pending.writeBytes(encoded);
                if (rewriteBuffer != null) {
                    rewriteBuffer.writeBytes(encoded);
                }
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

    // rewrite step 1, called under the keyspace lock at the same moment the data is frozen: from
    // here on, writes are kept for the new file too
    public void startRewrite() {
        bufferLock.lock();
        try {
            rewriteBuffer = new ByteArrayOutputStream();
        } finally {
            bufferLock.unlock();
        }
    }

    // rewrite step 2: `newFile` holds the frozen data. put the writes since the freeze on its end,
    // fsync it, swap it in over the old file, and carry on appending to it. both locks are held
    // for this, so appends wait - usually a few milliseconds, the length of the writes since the freeze
    public void finishRewrite(Path newFile) throws IOException {
        writeLock.lock();
        bufferLock.lock();
        try {
            try (FileOutputStream out = new FileOutputStream(newFile.toFile(), true)) {
                rewriteBuffer.writeTo(out);
                out.getChannel().force(false);
            }
            java.nio.file.Files.move(newFile, path, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            file.close();
            file = new FileOutputStream(path.toFile(), true);
            channel = file.getChannel();
            // everything appended so far is in the new file now, written and fsynced
            pending = new ByteArrayOutputStream();
            durable = appended;
            rewriteBuffer = null;
        } finally {
            bufferLock.unlock();
            writeLock.unlock();
        }
    }

    public void abortRewrite() {
        bufferLock.lock();
        try {
            rewriteBuffer = null;
        } finally {
            bufferLock.unlock();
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

    // straight into an exactly-sized array: no String per header (RJ-51 profile)
    public static byte[] encode(List<byte[]> command) {
        byte[] out = new byte[(int) encodedLength(command)];
        byte[] header = new byte[24];
        int at = 0;
        int len = RespWriter.header(header, '*', command.size());
        System.arraycopy(header, 0, out, at, len);
        at += len;
        for (byte[] arg : command) {
            len = RespWriter.header(header, '$', arg.length);
            System.arraycopy(header, 0, out, at, len);
            at += len;
            System.arraycopy(arg, 0, out, at, arg.length);
            at += arg.length;
            out[at++] = '\r';
            out[at++] = '\n';
        }
        return out;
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
