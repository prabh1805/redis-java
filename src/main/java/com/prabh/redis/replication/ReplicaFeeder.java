package com.prabh.redis.replication;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

// one replica. bytes get queued under the lock, own thread writes them out
public final class ReplicaFeeder {
    // this far behind gets cut off, like client-output-buffer-limit
    static final long MAX_QUEUED = 64L * 1024 * 1024;

    private final ReplicationMaster master;
    private final String address;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition more = lock.newCondition();
    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    private long queued;
    private boolean dropped;
    private volatile long sentOffset;
    private long queuedUpTo;

    ReplicaFeeder(ReplicationMaster master, String address, long startOffset) {
        this.master = master;
        this.address = address;
        this.sentOffset = startOffset;
        this.queuedUpTo = startOffset;
    }

    public String address() {
        return address;
    }

    public long sentOffset() {
        return sentOffset;
    }

    void queueHandshake(byte[] bytes) {
        push(bytes, 0);
    }

    void queueStream(byte[] bytes) {
        push(bytes, bytes.length);
    }

    private void push(byte[] bytes, long streamBytes) {
        lock.lock();
        try {
            if (dropped) {
                return;
            }
            queue.add(bytes);
            queued += bytes.length;
            queuedUpTo += streamBytes;
            if (queued > MAX_QUEUED) {
                dropped = true;
                System.out.printf("replication: dropping replica %s, %d MB behind%n", address, queued >> 20);
            }
            more.signalAll();
        } finally {
            lock.unlock();
        }
    }

    public void run(OutputStream out) {
        try {
            while (true) {
                byte[][] batch;
                long upTo;
                lock.lock();
                try {
                    while (queue.isEmpty() && !dropped) {
                        more.await();
                    }
                    if (dropped) {
                        return;
                    }
                    batch = queue.toArray(new byte[0][]);
                    queue.clear();
                    queued = 0;
                    upTo = queuedUpTo;
                } finally {
                    lock.unlock();
                }
                for (byte[] b : batch) {
                    out.write(b);
                }
                out.flush();
                sentOffset = upTo;
            }
        } catch (IOException | InterruptedException e) {
        } finally {
            master.detach(this);
        }
    }

    void stop() {
        lock.lock();
        try {
            dropped = true;
            more.signalAll();
        } finally {
            lock.unlock();
        }
    }
}
