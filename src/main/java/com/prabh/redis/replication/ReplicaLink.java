package com.prabh.redis.replication;

import com.prabh.redis.command.CommandHandler;
import com.prabh.redis.persistence.AofRewriter;
import com.prabh.redis.persistence.Snapshot;
import com.prabh.redis.protocol.RespDecoder;
import com.prabh.redis.store.Keyspace;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;

// the replica's end: a thread that keeps a connection to the master. PSYNC, then a full load or a
// continue, then every command in the stream applied as it arrives. if the link breaks it waits a
// second and asks to carry on from where it got to - partial if the master still has those bytes
public final class ReplicaLink {
    private final String host;
    private final int port;
    private final Keyspace keyspace;
    private final CommandHandler applier;   // no master, so it never refuses the master's writes
    private final AofRewriter aofRewriter;  // null without appendonly
    private volatile boolean stopped;
    private volatile Socket socket;
    private volatile String state = "connect";
    private volatile String replid = "?";
    private volatile long offset = -1;
    private Thread thread;

    public ReplicaLink(String host, int port, Keyspace keyspace, CommandHandler applier, AofRewriter aofRewriter) {
        this.host = host;
        this.port = port;
        this.keyspace = keyspace;
        this.applier = applier;
        this.aofRewriter = aofRewriter;
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    // redis's words: connect, connecting, sync, connected
    public String state() {
        return state;
    }

    // how much of the master's stream has been applied here (-1 before the first sync)
    public long offset() {
        return offset;
    }

    public void start() {
        thread = Thread.ofPlatform().daemon().name("replica-link").start(this::run);
    }

    public void stop() {
        stopped = true;
        Socket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (IOException e) {
                // closing anyway
            }
        }
    }

    private void run() {
        while (!stopped) {
            try (Socket s = new Socket(host, port)) {
                socket = s;
                state = "connecting";
                s.setTcpNoDelay(true);
                OutputStream out = s.getOutputStream();
                InputStream in = new BufferedInputStream(s.getInputStream(), 64 * 1024);
                byte[] askReplid = replid.getBytes(StandardCharsets.US_ASCII);
                byte[] askOffset = Long.toString(offset).getBytes(StandardCharsets.US_ASCII);
                out.write(("*3\r\n$5\r\nPSYNC\r\n$" + askReplid.length + "\r\n" + replid + "\r\n$" + askOffset.length
                        + "\r\n" + offset + "\r\n").getBytes(StandardCharsets.US_ASCII));
                out.flush();
                String reply = readLine(in);
                if (reply.startsWith("+FULLRESYNC ")) {
                    fullSync(reply, in);
                } else if (reply.startsWith("+CONTINUE")) {
                    System.out.printf("replication: continuing from offset %d%n", offset);
                } else {
                    throw new IOException("master said: " + reply);
                }
                state = "connected";
                stream(in);
            } catch (IOException e) {
                if (!stopped) {
                    state = "connect";
                    System.out.printf("replication: link to %s:%d down (%s), retrying in 1s%n", host, port, e.getMessage());
                    pause();
                }
            }
        }
    }

    private void fullSync(String reply, InputStream in) throws IOException {
        state = "sync";
        String[] parts = reply.split(" ");
        String newReplid = parts[1];
        long newOffset = Long.parseLong(parts[2].trim());
        String header = readLine(in);
        int length = Integer.parseInt(header.substring(1));
        byte[] snapshot = new byte[length];
        new DataInputStream(in).readFully(snapshot);
        long start = System.nanoTime();
        int keys;
        // clients wait while the data is swapped - same as redis loading an RDB on a replica
        keyspace.lock().lock();
        try {
            keyspace.clear();
            keys = Snapshot.load(snapshot, keyspace);
        } finally {
            keyspace.lock().unlock();
        }
        replid = newReplid;
        offset = newOffset;
        System.out.printf("replication: full resync from %s:%d, %d keys (%d KB) loaded in %d ms%n",
                host, port, keys, length / 1024, (System.nanoTime() - start) / 1_000_000);
        // the replica's own AOF has to describe the new data, not what was there before
        if (aofRewriter != null) {
            aofRewriter.start();
        }
    }

    private void stream(InputStream in) throws IOException {
        RespDecoder decoder = new RespDecoder();
        byte[] chunk = new byte[64 * 1024];
        long base = offset;
        while (!stopped) {
            int n = in.read(chunk);
            if (n == -1) {
                throw new IOException("master closed the link");
            }
            decoder.feed(chunk, 0, n);
            List<byte[]> command;
            while ((command = decoder.next()) != null) {
                applier.handle(command);
                offset = base + decoder.completedBytes();
            }
        }
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int b;
        while ((b = in.read()) != '\n') {
            if (b == -1) {
                throw new IOException("master closed the link");
            }
            if (b != '\r') {
                sb.append((char) b);
            }
        }
        return sb.toString();
    }

    private void pause() {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException e) {
            stopped = true;
        }
    }
}
