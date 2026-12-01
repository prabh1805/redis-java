package com.prabh.redis.persistence;

import com.prabh.redis.command.CommandHandler;
import com.prabh.redis.net.ByteReader;
import com.prabh.redis.protocol.RespParser;

import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

// startup: run every command in the AOF again, through the normal command path
public final class AofLoader {
    private AofLoader() {
    }

    // returns how many commands ran. a file that stops halfway through a command (the process died
    // mid-write) is cut back to the last whole one, like redis's aof-load-truncated. anything else
    // broken stops the server - better than starting up with half the data
    public static long load(Path path, CommandHandler handler) throws IOException {
        if (!Files.exists(path)) {
            return 0;
        }
        long commands = 0;
        long lastGood = 0;
        try (FileInputStream in = new FileInputStream(path.toFile())) {
            ByteReader reader = new ByteReader(new BufferedInputStream(in, 1 << 16));
            RespParser parser = new RespParser(reader);
            while (true) {
                List<byte[]> command;
                try {
                    command = parser.readCommand();
                } catch (com.prabh.redis.protocol.ProtocolException e) {
                    throw new IOException("bad AOF format at byte " + lastGood + ": " + e.getMessage());
                } catch (IOException e) {
                    System.out.printf("aof: last command cut off at byte %d (crash mid-write?) - truncating to the last whole command%n", lastGood);
                    try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
                        channel.truncate(lastGood);
                    }
                    return commands;
                }
                if (command == null) {
                    return commands;
                }
                handler.handle(command);
                lastGood = parser.completedBytes();
                commands++;
            }
        }
    }
}
