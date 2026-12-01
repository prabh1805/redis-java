package com.prabh.redis.replication;

import com.prabh.redis.admin.Stats;
import com.prabh.redis.command.Command;
import com.prabh.redis.command.CommandHandler;
import com.prabh.redis.command.CommandRegistry;
import com.prabh.redis.command.TestClient;
import com.prabh.redis.command.generic.DbsizeCommand;
import com.prabh.redis.command.generic.DelCommand;
import com.prabh.redis.command.generic.ExpireCommand;
import com.prabh.redis.command.generic.PexpireatCommand;
import com.prabh.redis.command.generic.TtlCommand;
import com.prabh.redis.command.hash.HgetallCommand;
import com.prabh.redis.command.hash.HsetCommand;
import com.prabh.redis.command.list.LrangeCommand;
import com.prabh.redis.command.list.RpushCommand;
import com.prabh.redis.command.server.PsyncCommand;
import com.prabh.redis.command.server.RoleCommand;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.command.zset.ZaddCommand;
import com.prabh.redis.command.zset.ZrangeCommand;
import com.prabh.redis.net.EventLoop;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

// a real master (event loop on a free port) and a real replica link, in one JVM. the replica talks to
// the master through a little proxy the test can cut, to fake a network blip
class ReplicationTest {

    private static List<Command> data() {
        return List.of(new SetCommand(), new GetCommand(), new DelCommand(), new ExpireCommand(), new PexpireatCommand(),
                new TtlCommand(), new RpushCommand(), new LrangeCommand(), new HsetCommand(), new HgetallCommand(),
                new ZaddCommand(), new ZrangeCommand(), new DbsizeCommand());
    }

    private final Keyspace masterKeys = new Keyspace();
    private final ReplicationMaster master = new ReplicationMaster(masterKeys);
    private final Keyspace replicaKeys = new Keyspace();
    private final ReplicationMaster replicaSide = new ReplicationMaster(replicaKeys);
    private Proxy proxy;
    private Thread loopThread;

    private void startMaster() throws IOException {
        List<Command> commands = new ArrayList<>(data());
        commands.add(new PsyncCommand(master));
        commands.add(new RoleCommand(master));
        CommandRegistry registry = new CommandRegistry(commands);
        EventLoop loop = new EventLoop(0, masterKeys, registry, new Stats(), null, master);
        loopThread = Thread.ofPlatform().daemon().start(() -> {
            try {
                loop.run();
            } catch (IOException e) {
                // done
            }
        });
        // writes to the master must go through a handler that knows the master, so they propagate
        masterHandler = new CommandHandler(new RespWriter(OutputStream.nullOutputStream()), masterKeys, registry, new Stats(), null, master);
        proxy = new Proxy(loop.port());
    }

    private CommandHandler masterHandler;

    private void write(String... args) throws IOException {
        masterHandler.handle(java.util.Arrays.stream(args).map(String::getBytes).toList());
    }

    private ReplicaLink follow() {
        List<Command> commands = new ArrayList<>(data());
        CommandRegistry applyRegistry = new CommandRegistry(commands);
        ReplicaLink link = new ReplicaLink("localhost", proxy.port(), replicaKeys,
                new CommandHandler(new RespWriter(OutputStream.nullOutputStream()), replicaKeys, applyRegistry), null);
        replicaSide.follow(link);
        return link;
    }

    // the replica-side client has to refuse writes, so it needs the replica's master object
    private String replicaSend(String... args) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        List<Command> commands = new ArrayList<>(data());
        commands.add(new RoleCommand(replicaSide));
        new CommandHandler(new RespWriter(out), replicaKeys, new CommandRegistry(commands), new Stats(), null, replicaSide)
                .handle(java.util.Arrays.stream(args).map(String::getBytes).toList());
        return out.toString();
    }

    private void waitUntilCaughtUp(ReplicaLink link) throws InterruptedException {
        long giveUp = System.nanoTime() + 5_000_000_000L;
        while ((link.offset() != master.offset() || !link.state().equals("connected")) && System.nanoTime() < giveUp) {
            Thread.sleep(10);
        }
        assertEquals(master.offset(), link.offset(), "replica didn't catch up");
    }

    @AfterEach
    void tearDown() throws IOException {
        replicaSide.stopFollowing();
        if (proxy != null) {
            proxy.close();
        }
    }

    @Test
    void aNewReplicaGetsEverythingThenEveryWrite() throws Exception {
        startMaster();
        write("SET", "s", "v");
        write("RPUSH", "l", "a", "b");
        write("HSET", "h", "f", "v");
        write("ZADD", "z", "1.5", "m");
        write("SET", "t", "v");
        write("EXPIRE", "t", "100");

        ReplicaLink link = follow();
        waitUntilCaughtUp(link);
        assertEquals("$1\r\nv\r\n", replicaSend("GET", "s"));
        assertEquals(":100\r\n", replicaSend("TTL", "t"));

        write("SET", "after", "1");
        write("DEL", "s");
        write("RPUSH", "l", "c");
        waitUntilCaughtUp(link);
        assertEquals("$1\r\n1\r\n", replicaSend("GET", "after"));
        assertEquals("$-1\r\n", replicaSend("GET", "s"));
        assertEquals(TestClient.array("a", "b", "c"), replicaSend("LRANGE", "l", "0", "-1"));
        assertEquals(TestClient.array("f", "v"), replicaSend("HGETALL", "h"));
        assertEquals(TestClient.array("m", "1.5"), replicaSend("ZRANGE", "z", "0", "-1", "WITHSCORES"));
        assertEquals(":5\r\n", replicaSend("DBSIZE"));
    }

    @Test
    void aReplicaRefusesClientWritesAndSaysWhatItIs() throws Exception {
        startMaster();
        ReplicaLink link = follow();
        waitUntilCaughtUp(link);
        assertEquals("-READONLY You can't write against a read only replica.\r\n", replicaSend("SET", "k", "v"));
        assertTrue(replicaSend("ROLE").startsWith("*5\r\n$5\r\nslave\r\n$9\r\nlocalhost\r\n"));
        replicaSide.stopFollowing();
        assertEquals("+OK\r\n", replicaSend("SET", "k", "v"));
        assertTrue(replicaSend("ROLE").startsWith("*3\r\n$6\r\nmaster\r\n"));
    }

    // the link drops; the replica reconnects and gets only what it missed
    @Test
    void aBrokenLinkResumesWithAPartialResync() throws Exception {
        startMaster();
        write("SET", "a", "1");
        ReplicaLink link = follow();
        waitUntilCaughtUp(link);
        String replidBefore = master.replid();

        proxy.cutConnections();
        write("SET", "b", "2");
        write("SET", "c", "3");
        waitUntilCaughtUp(link);

        assertEquals("$1\r\n3\r\n", replicaSend("GET", "c"));
        assertEquals(replidBefore, master.replid());
        assertEquals(2, proxy.connectionsMade(), "one reconnect");
        assertEquals(1, proxy.fullResyncsSeen(), "the reconnect was a +CONTINUE, not a second full resync");
    }

    @Test
    void fallingFurtherBehindThanTheBacklogMeansAFullResync() throws Exception {
        startMaster();
        ReplicaLink link = follow();
        waitUntilCaughtUp(link);
        proxy.cutConnections();
        proxy.refuseFor(500);
        byte[] big = new byte[400_000];
        for (int i = 0; i < 4; i++) {
            masterHandler.handle(List.of("SET".getBytes(), ("big" + i).getBytes(), big));
        }
        waitUntilCaughtUp(link);
        assertEquals(":4\r\n", replicaSend("DBSIZE"));
        assertEquals(2, proxy.fullResyncsSeen());
    }

    // RJ-49 regression: a replica connecting while other clients are busy used to kill the event loop
    // (selectNow() during the selected-key iteration -> ConcurrentModificationException)
    @Test
    void aReplicaJoiningMidLoadDoesNotBreakTheLoop() throws Exception {
        startMaster();
        java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
        List<Thread> writers = new ArrayList<>();
        int port = proxy.target;
        for (int c = 0; c < 20; c++) {
            int client = c;
            writers.add(Thread.ofVirtual().start(() -> {
                try (Socket s = new Socket("localhost", port)) {
                    s.setSoTimeout(3000);
                    InputStream in = s.getInputStream();
                    byte[] reply = new byte[5];
                    for (int i = 0; !stop.get(); i++) {
                        String k = "k" + client + "-" + i;
                        s.getOutputStream().write(("*3\r\n$3\r\nSET\r\n$" + k.length() + "\r\n" + k + "\r\n$1\r\nv\r\n").getBytes());
                        in.readNBytes(reply, 0, 5);
                    }
                } catch (IOException e) {
                    // test over
                }
            }));
        }
        Thread.sleep(200);
        for (int round = 0; round < 5; round++) {
            try (Socket replica = new Socket("localhost", port)) {
                replica.setSoTimeout(3000);
                replica.getOutputStream().write("*3\r\n$5\r\nPSYNC\r\n$1\r\n?\r\n$2\r\n-1\r\n".getBytes());
                assertTrue(new String(replica.getInputStream().readNBytes(11)).startsWith("+FULLRESYNC"));
            }
        }
        stop.set(true);
        for (Thread t : writers) {
            t.join();
        }
        try (Socket s = new Socket("localhost", port)) {
            s.setSoTimeout(3000);
            s.getOutputStream().write("*1\r\n$6\r\nDBSIZE\r\n".getBytes());
            assertEquals(':', s.getInputStream().read(), "the loop is still answering");
        }
    }

    // a man-in-the-middle the test controls: forwards bytes both ways, can drop every connection,
    // and counts +FULLRESYNC replies going past
    private static final class Proxy {
        private final ServerSocket server = new ServerSocket(0);
        final int target;
        private final List<Socket> open = new java.util.concurrent.CopyOnWriteArrayList<>();
        private volatile int made;
        private volatile int fulls;
        private volatile long refuseUntil;

        Proxy(int target) throws IOException {
            this.target = target;
            Thread.ofPlatform().daemon().start(this::accept);
        }

        int port() {
            return server.getLocalPort();
        }

        int connectionsMade() {
            return made;
        }

        int fullResyncsSeen() {
            return fulls;
        }

        void refuseFor(long ms) {
            refuseUntil = System.currentTimeMillis() + ms;
        }

        void cutConnections() throws IOException {
            for (Socket s : open) {
                s.close();
            }
            open.clear();
        }

        void close() throws IOException {
            cutConnections();
            server.close();
        }

        private void accept() {
            try {
                while (true) {
                    Socket client = server.accept();
                    if (System.currentTimeMillis() < refuseUntil) {
                        client.close();
                        continue;
                    }
                    Socket upstream = new Socket("localhost", target);
                    open.add(client);
                    open.add(upstream);
                    made++;
                    pump(client.getInputStream(), upstream.getOutputStream(), false);
                    pump(upstream.getInputStream(), client.getOutputStream(), true);
                }
            } catch (IOException e) {
                // closed
            }
        }

        private void pump(InputStream in, OutputStream out, boolean fromMaster) {
            Thread.ofPlatform().daemon().start(() -> {
                byte[] buf = new byte[64 * 1024];
                boolean first = true;
                try {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (fromMaster && first && new String(buf, 0, Math.min(n, 12)).startsWith("+FULLRESYNC")) {
                            fulls++;
                        }
                        first = false;
                        out.write(buf, 0, n);
                        out.flush();
                    }
                } catch (IOException e) {
                    // cut
                } finally {
                    try {
                        in.close();
                        out.close();
                    } catch (IOException e) {
                        // already
                    }
                }
            });
        }
    }
}
