package com.prabh.redis.net;

import com.prabh.redis.admin.Stats;
import com.prabh.redis.command.CommandHandler;
import com.prabh.redis.command.CommandRegistry;
import com.prabh.redis.persistence.Aof;
import com.prabh.redis.protocol.ProtocolException;
import com.prabh.redis.protocol.RespDecoder;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.replication.ReplicaFeeder;
import com.prabh.redis.replication.ReplicationMaster;
import com.prabh.redis.store.Keyspace;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

// redis's model: one thread, one selector, every socket non-blocking. each pass of the loop
//   1. reads whatever every ready client sent and runs all the whole commands in it
//   2. waits once for the AOF to cover the whole batch (group commit falls out of the loop for free)
//   3. writes the replies, keeping whatever a socket won't take yet for when it's writable again
// commands still take the keyspace lock, but only the expiry collector and the admin API ever
// compete for it here, so it's uncontended almost all the time
public class EventLoop {
    // after a protocol error: send the error, then keep reading and dropping input for up to this
    // long before closing, so the client gets the error instead of a connection reset
    private static final long DRAIN_NANOS = 1_000_000_000L;

    private final Selector selector;
    private final ServerSocketChannel listener;
    private final Keyspace keyspace;
    private final CommandRegistry registry;
    private final Stats stats;
    private final Aof aof;
    private final ReplicationMaster master;
    private final ByteBuffer readBuffer = ByteBuffer.allocate(64 * 1024);
    private final List<Client> draining = new ArrayList<>();
    // replicas found this pass. moved out only after the pass: cancelling a key needs a selectNow()
    // to finish, and calling that while iterating the selected keys threw a
    // ConcurrentModificationException and killed the loop (found in RJ-49)
    private final List<Client> handOvers = new ArrayList<>();

    private final class Client {
        final SocketChannel channel;
        final RespDecoder decoder = new RespDecoder();
        final ByteArrayOutputStream replies = new ByteArrayOutputStream();
        final CommandHandler handler;
        ByteBuffer unsent;
        ReplicaFeeder feeder;
        boolean closing;
        long drainUntil;

        Client(SocketChannel channel) {
            this.channel = channel;
            this.handler = new CommandHandler(new RespWriter(replies), keyspace, registry, stats, aof, master);
            handler.deferAofWaits();
        }
    }

    public EventLoop(int port, Keyspace keyspace, CommandRegistry registry, Stats stats, Aof aof) throws IOException {
        this(port, keyspace, registry, stats, aof, null);
    }

    public EventLoop(int port, Keyspace keyspace, CommandRegistry registry, Stats stats, Aof aof,
                     ReplicationMaster master) throws IOException {
        this.master = master;
        this.keyspace = keyspace;
        this.registry = registry;
        this.stats = stats;
        this.aof = aof;
        this.selector = Selector.open();
        this.listener = ServerSocketChannel.open();
        listener.bind(new InetSocketAddress(port), 511);
        listener.configureBlocking(false);
        listener.register(selector, SelectionKey.OP_ACCEPT);
    }

    public int port() {
        return listener.socket().getLocalPort();
    }

    public void run() throws IOException {
        List<Client> touched = new ArrayList<>();
        while (true) {
            // wake up now and then even if nothing happens, to finish off draining clients
            selector.select(draining.isEmpty() ? 0 : 100);
            long aofPosition = -1;
            touched.clear();
            Iterator<SelectionKey> keys = selector.selectedKeys().iterator();
            while (keys.hasNext()) {
                SelectionKey key = keys.next();
                keys.remove();
                if (!key.isValid()) {
                    continue;
                }
                if (key.isAcceptable()) {
                    accept();
                    continue;
                }
                Client client = (Client) key.attachment();
                if (key.isReadable()) {
                    aofPosition = Math.max(aofPosition, read(client, key));
                    touched.add(client);
                }
                if (key.isValid() && key.isWritable()) {
                    write(client, key);
                }
            }
            // one wait for everything this pass wrote: with fsync always, that's one fsync for
            // however many clients sent writes - redis gets the same from beforeSleep()
            if (aofPosition >= 0) {
                aof.waitFor(aofPosition);
            }
            for (Client client : touched) {
                SelectionKey key = client.channel.keyFor(selector);
                if (key != null && key.isValid()) {
                    queueReplies(client);
                    write(client, key);
                }
            }
            finishDraining();
            finishHandOvers();
        }
    }

    private void accept() throws IOException {
        SocketChannel channel;
        while ((channel = listener.accept()) != null) {
            channel.configureBlocking(false);
            channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
            channel.register(selector, SelectionKey.OP_READ, new Client(channel));
            stats.clientConnected();
        }
    }

    // reads until the socket has nothing more right now, running every whole command as it goes.
    // returns how far into the AOF this client's writes went, or -1
    private long read(Client client, SelectionKey key) {
        long aofPosition = -1;
        try {
            while (true) {
                readBuffer.clear();
                int n = client.channel.read(readBuffer);
                if (n == -1) {
                    close(client, key);
                    return aofPosition;
                }
                if (n == 0) {
                    return aofPosition;
                }
                if (client.closing) {
                    continue;   // draining after a protocol error: input is just dropped
                }
                client.decoder.feed(readBuffer.array(), 0, n);
                List<byte[]> command;
                while ((command = client.decoder.next()) != null) {
                    client.handler.handle(command);
                    ReplicaFeeder feeder = client.handler.takeHandOver();
                    if (feeder != null) {
                        key.cancel();
                        client.feeder = feeder;
                        handOvers.add(client);
                        return aofPosition;
                    }
                }
                aofPosition = Math.max(aofPosition, client.handler.takeAofPosition());
                if (n < readBuffer.capacity()) {
                    return aofPosition;
                }
            }
        } catch (ProtocolException e) {
            client.replies.writeBytes(("-ERR Protocol error: " + e.getMessage() + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            client.closing = true;
            client.drainUntil = System.nanoTime() + DRAIN_NANOS;
            return Math.max(aofPosition, client.handler.takeAofPosition());
        } catch (IOException e) {
            close(client, key);
            return aofPosition;
        }
    }

    // replicas leave the loop and get their own thread with a blocking socket, so however slowly
    // they read, nobody else waits for them
    private void finishHandOvers() throws IOException {
        if (handOvers.isEmpty()) {
            return;
        }
        selector.selectNow();   // completes the cancels, so the channels can go back to blocking mode
        for (Client client : handOvers) {
            client.channel.configureBlocking(true);
            stats.clientDisconnected();
            ReplicaFeeder feeder = client.feeder;
            Thread.ofPlatform().name("replica-feed").start(() -> {
                try (SocketChannel channel = client.channel) {
                    feeder.run(Channels.newOutputStream(channel));
                } catch (IOException e) {
                    // gone
                }
            });
        }
        handOvers.clear();
    }

    private void queueReplies(Client client) {
        if (client.replies.size() == 0) {
            return;
        }
        byte[] fresh = client.replies.toByteArray();
        client.replies.reset();
        if (client.unsent == null || !client.unsent.hasRemaining()) {
            client.unsent = ByteBuffer.wrap(fresh);
            return;
        }
        ByteBuffer joined = ByteBuffer.allocate(client.unsent.remaining() + fresh.length);
        joined.put(client.unsent).put(fresh).flip();
        client.unsent = joined;
    }

    private void write(Client client, SelectionKey key) {
        try {
            if (client.unsent != null && client.unsent.hasRemaining()) {
                client.channel.write(client.unsent);
            }
            boolean done = client.unsent == null || !client.unsent.hasRemaining();
            // only ask to hear about writability while there's something waiting to go out
            key.interestOps(done ? SelectionKey.OP_READ : SelectionKey.OP_READ | SelectionKey.OP_WRITE);
            if (done && client.closing && !draining.contains(client)) {
                client.channel.shutdownOutput();
                draining.add(client);
            }
        } catch (IOException e) {
            close(client, key);
        }
    }

    private void finishDraining() {
        long now = System.nanoTime();
        draining.removeIf(client -> {
            if (!client.channel.isOpen()) {
                return true;
            }
            if (now >= client.drainUntil) {
                close(client, client.channel.keyFor(selector));
                return true;
            }
            return false;
        });
    }

    private void close(Client client, SelectionKey key) {
        if (key != null) {
            key.cancel();
        }
        try {
            if (client.channel.isOpen()) {
                client.channel.close();
                stats.clientDisconnected();
            }
        } catch (IOException e) {
            // closing anyway
        }
    }
}
