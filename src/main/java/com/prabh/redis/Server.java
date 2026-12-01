package com.prabh.redis;

import com.prabh.redis.admin.AdminServer;
import com.prabh.redis.admin.Stats;
import com.prabh.redis.command.Command;
import com.prabh.redis.command.CommandHandler;
import com.prabh.redis.command.CommandRegistry;
import com.prabh.redis.command.connection.EchoCommand;
import com.prabh.redis.command.connection.PingCommand;
import com.prabh.redis.command.generic.DbsizeCommand;
import com.prabh.redis.command.generic.DelCommand;
import com.prabh.redis.command.generic.ExistsCommand;
import com.prabh.redis.command.generic.ExpireCommand;
import com.prabh.redis.command.generic.KeysCommand;
import com.prabh.redis.command.generic.PersistCommand;
import com.prabh.redis.command.generic.PexpireatCommand;
import com.prabh.redis.command.generic.ScanCommand;
import com.prabh.redis.command.generic.TtlCommand;
import com.prabh.redis.command.generic.TypeCommand;
import com.prabh.redis.command.hash.HdelCommand;
import com.prabh.redis.command.hash.HgetCommand;
import com.prabh.redis.command.hash.HgetallCommand;
import com.prabh.redis.command.hash.HsetCommand;
import com.prabh.redis.command.list.LlenCommand;
import com.prabh.redis.command.list.LpopCommand;
import com.prabh.redis.command.list.LpushCommand;
import com.prabh.redis.command.list.LrangeCommand;
import com.prabh.redis.command.list.RpopCommand;
import com.prabh.redis.command.list.RpushCommand;
import com.prabh.redis.command.set.SaddCommand;
import com.prabh.redis.command.set.SismemberCommand;
import com.prabh.redis.command.set.SmembersCommand;
import com.prabh.redis.command.set.SremCommand;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.command.string.SetexCommand;
import com.prabh.redis.command.zset.ZaddCommand;
import com.prabh.redis.command.zset.ZrangeCommand;
import com.prabh.redis.command.zset.ZrangebyscoreCommand;
import com.prabh.redis.command.zset.ZremCommand;
import com.prabh.redis.command.zset.ZscoreCommand;
import com.prabh.redis.net.ByteReader;
import com.prabh.redis.net.EventLoop;
import com.prabh.redis.persistence.Aof;
import com.prabh.redis.persistence.AofLoader;
import com.prabh.redis.persistence.AofRewriter;
import com.prabh.redis.persistence.Snapshot;
import com.prabh.redis.persistence.SnapshotSaver;
import com.prabh.redis.command.server.BgsaveCommand;
import com.prabh.redis.command.server.SaveCommand;
import com.prabh.redis.command.server.PsyncCommand;
import com.prabh.redis.command.server.RoleCommand;
import com.prabh.redis.replication.ReplicaFeeder;
import com.prabh.redis.replication.ReplicaLink;
import com.prabh.redis.command.server.ReplicaofCommand;
import com.prabh.redis.replication.ReplicationMaster;
import com.prabh.redis.command.server.BgrewriteaofCommand;
import com.prabh.redis.protocol.ProtocolException;
import com.prabh.redis.protocol.RespParser;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.ExpiryCollector;
import com.prabh.redis.store.Keyspace;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;

public class Server {
    ServerSocket serverSocket;

    public Server(int port) throws IOException {
        // 511 like redis's tcp-backlog. java's default is 50: with 1000 clients connecting at once the
        // kernel dropped the overflow and redis-benchmark sat waiting forever (found in RJ-46)
        serverSocket = new ServerSocket(port, 511);
    }

    public Socket acceptClient() throws IOException {
        return serverSocket.accept();
    }

    public static void main(String[] args) throws IOException {
        Config config = Config.parse(args);
        Server server = new Server(config.port());
        Keyspace keyspace = new Keyspace();
        List<Command> commands = new ArrayList<>(List.of(
                new PingCommand(), new EchoCommand(),
                new DelCommand(), new ExistsCommand(), new TypeCommand(),
                new ExpireCommand(), new TtlCommand(), new PersistCommand(), new PexpireatCommand(), new DbsizeCommand(),
                new ScanCommand(), new KeysCommand(),
                new GetCommand(), new SetCommand(), new SetexCommand(),
                new LpushCommand(), new RpushCommand(), new LpopCommand(), new RpopCommand(),
                new LrangeCommand(), new LlenCommand(),
                new HsetCommand(), new HgetCommand(), new HgetallCommand(), new HdelCommand(),
                new SaddCommand(), new SremCommand(), new SmembersCommand(), new SismemberCommand(),
                new ZaddCommand(), new ZscoreCommand(), new ZrangeCommand(), new ZrangebyscoreCommand(),
                new ZremCommand()
        ));
        CommandRegistry replayRegistry = new CommandRegistry(commands);

        Path snapshotPath = config.dir().resolve("dump.rjdb");
        Aof aof = null;
        // like redis: with appendonly on, the AOF is the source of truth; otherwise the snapshot
        if (!config.appendOnly() && Files.exists(snapshotPath)) {
            long start = System.nanoTime();
            keyspace.lock().lock();
            try {
                int loaded = Snapshot.load(snapshotPath, keyspace);
                System.out.printf("snapshot: loaded %d keys in %d ms%n", loaded, (System.nanoTime() - start) / 1_000_000);
            } finally {
                keyspace.lock().unlock();
            }
        }
        if (config.appendOnly()) {
            Path aofPath = config.dir().resolve("appendonly.aof");
            long start = System.nanoTime();
            // replay without logging: these commands are already in the file
            CommandHandler replay = new CommandHandler(new RespWriter(OutputStream.nullOutputStream()), keyspace, replayRegistry);
            long replayed = AofLoader.load(aofPath, replay);
            System.out.printf("aof: replayed %d commands in %d ms, %d keys%n", replayed,
                    (System.nanoTime() - start) / 1_000_000, keyspace.size());
            aof = new Aof(aofPath, config.fsync());
        }
        Aof appendOnly = aof;
        // server commands need the persistence objects, so they join the list once those exist
        SnapshotSaver saver = new SnapshotSaver(keyspace, snapshotPath);
        commands.add(new SaveCommand(saver));
        commands.add(new BgsaveCommand(saver));
        // one rewriter, so BGREWRITEAOF and a replica's post-sync rewrite can't run at the same time
        AofRewriter aofRewriter = new AofRewriter(keyspace, aof, config.dir().resolve("appendonly.aof"));
        commands.add(new BgrewriteaofCommand(aofRewriter));
        ReplicationMaster master = new ReplicationMaster(keyspace);
        commands.add(new PsyncCommand(master));
        commands.add(new RoleCommand(master));
        AofRewriter rewriter = aof == null ? null : aofRewriter;
        // the master's stream is applied by a handler with no master of its own, so it's never READONLY
        // and never propagated further. it does keep this server's AOF up to date
        AtomicReference<CommandRegistry> registryRef = new AtomicReference<>();
        Stats stats = new Stats();
        BiFunction<String, Integer, ReplicaLink> newLink = (host, port) -> new ReplicaLink(host, port, keyspace,
                new CommandHandler(new RespWriter(OutputStream.nullOutputStream()), keyspace, registryRef.get(), stats, appendOnly),
                rewriter);
        commands.add(new ReplicaofCommand(master, newLink));
        CommandRegistry commandRegistry = new CommandRegistry(commands);
        registryRef.set(commandRegistry);
        if (config.replicaOfHost() != null) {
            master.follow(newLink.apply(config.replicaOfHost(), config.replicaOfPort()));
        }
        new ExpiryCollector(keyspace).start();
        stats.start();
        AdminServer admin = new AdminServer(config.adminPort(), keyspace, stats);
        admin.start();
        if (config.io() == Config.Io.EVENTLOOP) {
            server.serverSocket.close();
            EventLoop loop = new EventLoop(config.port(), keyspace, commandRegistry, stats, appendOnly, master);
            System.out.println("Listening on port " + loop.port() + " (event loop), dashboard on http://localhost:" + admin.port());
            loop.run();
            return;
        }
        System.out.println("Listening on port " + server.serverSocket.getLocalPort()
                + " (thread per connection), dashboard on http://localhost:" + admin.port());
        while(true){
            Socket clientSocket = server.acceptClient();

            // same as the event loop and redis: small replies go out now, not after Nagle's delay
            clientSocket.setTcpNoDelay(true);
            Thread.ofVirtual().start(() -> {
                stats.clientConnected();
                try (clientSocket) {
                    // buffered so replies built under the keyspace lock don't hit the socket until flush
                    OutputStream out = new BufferedOutputStream(clientSocket.getOutputStream());
                    ByteReader reader = new ByteReader(clientSocket.getInputStream());
                    RespParser parser = new RespParser(reader);
                    RespWriter respWriter = new RespWriter(out);
                    CommandHandler handler = new CommandHandler(respWriter, keyspace, commandRegistry, stats, appendOnly, master);

                    try {
                        while (true) {
                            List<byte[]> command = parser.readCommand();
                            if (command == null) break;
                            handler.handle(command);
                            // a replica: this thread becomes its feed until it goes away
                            ReplicaFeeder feeder = handler.takeHandOver();
                            if (feeder != null) {
                                feeder.run(out);
                                break;
                            }
                        }
                    } catch (ProtocolException e) {
                        respWriter.writeError(("ERR Protocol error: " + e.getMessage()).getBytes(StandardCharsets.ISO_8859_1));
                        respWriter.flush();
                        drain(clientSocket, 32 * 1024 * 1024);
                    }
                } catch (IOException e) {
                    // socket error, or the error reply itself failed — nothing to say
                } finally {
                    stats.clientDisconnected();
                }
            });

        }
    }

    private static void drain(Socket socket, int limit) throws IOException {
        InputStream in = socket.getInputStream();
        byte[] scratch = new byte[8192];
        int total = 0;
        long deadline = System.nanoTime() + 1_000_000_000L;   // 1 second
        try {
            while (total < limit) {
                long remainingMs = (deadline - System.nanoTime()) / 1_000_000;
                if (remainingMs <= 0) break;
                socket.setSoTimeout((int) remainingMs);
                int n = in.read(scratch);
                if (n == -1) break;
                total += n;
            }
        } catch (SocketTimeoutException e) {
            // client stopped sending — close anyway
        }
    }
}