package com.prabh.redis;

import com.prabh.redis.admin.AdminServer;
import com.prabh.redis.admin.Stats;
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
import java.util.List;

public class Server {
    private static final int ADMIN_PORT = 8080;

    ServerSocket serverSocket;

    public Server() throws IOException {
        serverSocket = new ServerSocket(6379);
    }

    public Socket acceptClient() throws IOException {
        return serverSocket.accept();
    }

    public static void main(String[] args) throws IOException {
        Server server = new Server();
        Keyspace keyspace = new Keyspace();
        new ExpiryCollector(keyspace).start();
        Stats stats = new Stats();
        stats.start();
        AdminServer admin = new AdminServer(ADMIN_PORT, keyspace, stats);
        admin.start();
        System.out.println("Listening on port " + server.serverSocket.getLocalPort()
                + ", dashboard on http://localhost:" + admin.port());
        CommandRegistry commandRegistry = new CommandRegistry(List.of(
                new PingCommand(), new EchoCommand(),
                new DelCommand(), new ExistsCommand(), new TypeCommand(),
                new ExpireCommand(), new TtlCommand(), new PersistCommand(), new DbsizeCommand(),
                new ScanCommand(), new KeysCommand(),
                new GetCommand(), new SetCommand(), new SetexCommand(),
                new LpushCommand(), new RpushCommand(), new LpopCommand(), new RpopCommand(),
                new LrangeCommand(), new LlenCommand(),
                new HsetCommand(), new HgetCommand(), new HgetallCommand(), new HdelCommand(),
                new SaddCommand(), new SremCommand(), new SmembersCommand(), new SismemberCommand(),
                new ZaddCommand(), new ZscoreCommand(), new ZrangeCommand(), new ZrangebyscoreCommand(),
                new ZremCommand()
        ));
        while(true){
            Socket clientSocket = server.acceptClient();

            Thread.ofVirtual().start(() -> {
                stats.clientConnected();
                try (clientSocket) {
                    // buffered so replies built under the keyspace lock don't hit the socket until flush
                    OutputStream out = new BufferedOutputStream(clientSocket.getOutputStream());
                    ByteReader reader = new ByteReader(clientSocket.getInputStream());
                    RespParser parser = new RespParser(reader);
                    RespWriter respWriter = new RespWriter(out);
                    CommandHandler handler = new CommandHandler(respWriter, keyspace, commandRegistry, stats);

                    try {
                        while (true) {
                            List<byte[]> command = parser.readCommand();
                            if (command == null) break;
                            handler.handle(command);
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