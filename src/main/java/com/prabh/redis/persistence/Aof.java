package com.prabh.redis.persistence;

import com.prabh.redis.protocol.RespWriter;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

// append-only file with group commit: append() just buffers under the keyspace lock,
// waitFor() runs outside it and whoever gets there first writes + fsyncs the whole batch
public class Aof implements Closeable {

    public enum Fsync {
        ALWAYS,   // before every reply. lose nothing, pay a disk flush per batch
        EVERYSEC, // once a second on a background thread. a crash of the machine loses up to ~1s
        NO        // never - the OS writes it back when it likes
    }

    private final Path path;
    private final Fsync fsync;
    private FileOutputStream file;
    private FileChannel channel;
    private final ScheduledExecutorService syncer;

    private final ReentrantLock bufferLock = new ReentrantLock();
    private ByteArrayOutputStream pending = new ByteArrayOutputStream();
    private long appended;
    // writes since the rewrite froze the data
    private ByteArrayOutputStream rewriteBuffer;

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

    // under the keyspace lock so order matches execution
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

    public void waitFor(long position) throws IOException {
        if (position <= durable) {
            return;
        }
        writeLock.lock();
        try {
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

    // rewrite step 1: called while the data is frozen, start keeping new writes
    public void startRewrite() {
        bufferLock.lock();
        try {
            rewriteBuffer = new ByteArrayOutputStream();
        } finally {
            bufferLock.unlock();
        }
    }

    // rewrite step 2: append writes since the freeze, fsync, swap the file in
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
