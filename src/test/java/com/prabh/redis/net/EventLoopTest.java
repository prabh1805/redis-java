package com.prabh.redis.net;

import com.prabh.redis.admin.Stats;
import com.prabh.redis.command.CommandHandler;
import com.prabh.redis.command.CommandRegistry;
import com.prabh.redis.command.connection.PingCommand;
import com.prabh.redis.command.generic.DbsizeCommand;
import com.prabh.redis.command.list.LlenCommand;
import com.prabh.redis.command.list.LrangeCommand;
import com.prabh.redis.command.list.RpushCommand;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.persistence.Aof;
import com.prabh.redis.persistence.AofLoader;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.*;

// the event loop over real sockets on a free port - the sockets are the thing under test here
class EventLoopTest {

    @TempDir
    Path dir;

    private EventLoop loop;
    private Thread loopThread;
    private Keyspace keyspace;
    private Aof aof;

    private int start(Aof.Fsync fsync) throws IOException {
        keyspace = new Keyspace();
        aof = fsync == null ? null : new Aof(dir.resolve("appendonly.aof"), fsync);
        CommandRegistry registry = new CommandRegistry(List.of(new PingCommand(), new SetCommand(), new GetCommand(),
                new RpushCommand(), new LlenCommand(), new LrangeCommand(), new DbsizeCommand()));
        loop = new EventLoop(0, keyspace, registry, new Stats(), aof);
        loopThread = Thread.ofPlatform().daemon().start(() -> {
            try {
                loop.run();
            } catch (IOException e) {
                // test over
            }
        });
        return loop.port();
    }

    @AfterEach
    void stop() throws IOException {
        if (loopThread != null) {
            loopThread.interrupt();
        }
        if (aof != null) {
            aof.close();
        }
    }

    private static byte[] cmd(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(("*" + args.length + "\r\n").getBytes());
        for (String a : args) {
            out.writeBytes(("$" + a.length() + "\r\n" + a + "\r\n").getBytes());
        }
        return out.toByteArray();
    }

    // reads exactly one RESP reply line-by-line (enough for the replies these tests get)
    private static String readReply(InputStream in) throws IOException {
        String line = readLine(in);
        if (line.startsWith("$") && !line.equals("$-1")) {
            int n = Integer.parseInt(line.substring(1));
            byte[] data = in.readNBytes(n + 2);
            return line + "\r\n" + new String(data, 0, n, StandardCharsets.ISO_8859_1);
        }
        if (line.startsWith("*")) {
            StringBuilder sb = new StringBuilder(line);
            for (int i = Integer.parseInt(line.substring(1)); i > 0; i--) {
                sb.append("|").append(readReply(in));
            }
            return sb.toString();
        }
        return line;
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int b;
        while ((b = in.read()) != '\n') {
            if (b == -1) {
                throw new IOException("closed");
            }
            if (b != '\r') {
                sb.append((char) b);
            }
        }
        return sb.toString();
    }

    @Test
    void answersCommandsAndInlineToo() throws Exception {
        int port = start(null);
        try (Socket s = new Socket("localhost", port)) {
            OutputStream out = s.getOutputStream();
            InputStream in = new BufferedInputStream(s.getInputStream());
            out.write(cmd("SET", "k", "v"));
            assertEquals("+OK", readReply(in));
            out.write("GET k\r\n".getBytes());
            assertEquals("$1\r\nv", readReply(in));
        }
    }

    @Test
    void aPipelineOf1000ComesBackInOrder() throws Exception {
        int port = start(null);
        try (Socket s = new Socket("localhost", port)) {
            ByteArrayOutputStream batch = new ByteArrayOutputStream();
            for (int i = 0; i < 1000; i++) {
                batch.writeBytes(cmd("RPUSH", "l", "item" + i));
            }
            s.getOutputStream().write(batch.toByteArray());
            InputStream in = new BufferedInputStream(s.getInputStream());
            for (int i = 1; i <= 1000; i++) {
                assertEquals(":" + i, readReply(in));
            }
        }
    }

    @Test
    void manyClientsAtOnceLoseNothing() throws Exception {
        int port = start(null);
        ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>();
        List<Thread> threads = new ArrayList<>();
        for (int c = 0; c < 50; c++) {
            threads.add(Thread.ofVirtual().start(() -> {
                try (Socket s = new Socket("localhost", port)) {
                    InputStream in = new BufferedInputStream(s.getInputStream());
                    for (int i = 0; i < 200; i++) {
                        s.getOutputStream().write(cmd("RPUSH", "shared", "x"));
                        readReply(in);
                    }
                } catch (Throwable e) {
                    errors.add(e);
                }
            }));
        }
        for (Thread t : threads) {
            t.join();
        }
        assertTrue(errors.isEmpty(), () -> errors.peek().toString());
        try (Socket s = new Socket("localhost", port)) {
            s.getOutputStream().write(cmd("LLEN", "shared"));
            assertEquals(":10000", readReply(new BufferedInputStream(s.getInputStream())));
        }
    }

    // a reply too big for the socket buffer goes out in pieces as the client reads
    @Test
    void aHugeReplyArrivesWholeThroughPartialWrites() throws Exception {
        int port = start(null);
        try (Socket s = new Socket("localhost", port)) {
            InputStream in = new BufferedInputStream(s.getInputStream());
            ByteArrayOutputStream batch = new ByteArrayOutputStream();
            String item = "x".repeat(100);
            for (int i = 0; i < 15_000; i++) {
                batch.writeBytes(cmd("RPUSH", "big", item));
            }
            s.getOutputStream().write(batch.toByteArray());
            for (int i = 0; i < 15_000; i++) {
                readReply(in);
            }
            s.getOutputStream().write(cmd("LRANGE", "big", "0", "-1"));
            Thread.sleep(200);   // let the server fill the socket buffer before we start reading
            String reply = readReply(in);
            assertTrue(reply.startsWith("*15000|"));
            assertEquals(15_001, reply.split("\\|").length);
        }
    }

    @Test
    void aProtocolErrorIsAnsweredThenTheConnectionCloses() throws Exception {
        int port = start(null);
        try (Socket s = new Socket("localhost", port)) {
            s.getOutputStream().write("*1\r\n$x\r\n".getBytes());
            InputStream in = s.getInputStream();
            assertEquals("-ERR Protocol error: invalid bulk length", readLine(in));
            s.setSoTimeout(3000);
            assertEquals(-1, in.read());
        }
        // and the server is fine for everyone else
        try (Socket s = new Socket("localhost", port)) {
            s.getOutputStream().write(cmd("PING"));
            assertEquals("+PONG", readReply(s.getInputStream()));
        }
    }

    @Test
    void aClientVanishingMidCommandHurtsNobody() throws Exception {
        int port = start(null);
        try (Socket s = new Socket("localhost", port)) {
            s.getOutputStream().write("*3\r\n$3\r\nSET\r\n$1\r\nk".getBytes());
        }
        try (Socket s = new Socket("localhost", port)) {
            s.getOutputStream().write(cmd("DBSIZE"));
            assertEquals(":0", readReply(s.getInputStream()));
        }
    }

    // group commit in the loop: one wait per pass, and every acknowledged write in the file
    @Test
    void withFsyncAlwaysEveryAcknowledgedWriteIsInTheLog() throws Exception {
        int port = start(Aof.Fsync.ALWAYS);
        List<Thread> threads = new ArrayList<>();
        for (int c = 0; c < 10; c++) {
            int client = c;
            threads.add(Thread.ofVirtual().start(() -> {
                try (Socket s = new Socket("localhost", port)) {
                    InputStream in = new BufferedInputStream(s.getInputStream());
                    for (int i = 0; i < 30; i++) {
                        s.getOutputStream().write(cmd("SET", "k" + client + ":" + i, "v"));
                        assertEquals("+OK", readReply(in));
                    }
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }));
        }
        for (Thread t : threads) {
            t.join();
        }
        Keyspace fresh = new Keyspace();
        long replayed = AofLoader.load(dir.resolve("appendonly.aof"), new CommandHandler(
                new RespWriter(OutputStream.nullOutputStream()), fresh, new CommandRegistry(List.of(new SetCommand()))));
        assertEquals(300, replayed);
    }
}
