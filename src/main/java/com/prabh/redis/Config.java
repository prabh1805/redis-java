package com.prabh.redis;

import com.prabh.redis.persistence.Aof;

import java.nio.file.Path;
import java.util.Locale;

// command line, redis-server style: --port 6379 --appendonly yes --appendfsync everysec --dir .
public record Config(int port, int adminPort, boolean appendOnly, Aof.Fsync fsync, Path dir, Io io,
                     String replicaOfHost, int replicaOfPort) {

    // how client connections are served - the phase 6 experiment
    public enum Io {
        THREADS,   // a virtual thread per connection, blocking I/O, commands under the keyspace lock
        EVENTLOOP  // one thread, a selector, non-blocking sockets - redis's model
    }

    public static Config parse(String[] args) {
        int port = 6379;
        int adminPort = 8080;
        boolean appendOnly = false;
        Aof.Fsync fsync = Aof.Fsync.EVERYSEC;
        Path dir = Path.of(".");
        // the event loop won or tied at every connection count in RJ-46, so it's the default
        Io io = Io.EVENTLOOP;
        String replicaOfHost = null;
        int replicaOfPort = 0;
        for (int i = 0; i < args.length; i++) {
            String name = args[i];
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("missing value for " + name);
            }
            String value = args[++i];
            if (name.equals("--replicaof")) {
                // two values: host and port
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException("--replicaof takes a host and a port");
                }
                replicaOfHost = value;
                replicaOfPort = Integer.parseInt(args[++i]);
                continue;
            }
            switch (name) {
                case "--port" -> port = Integer.parseInt(value);
                case "--admin-port" -> adminPort = Integer.parseInt(value);
                case "--appendonly" -> appendOnly = yesNo(name, value);
                case "--appendfsync" -> fsync = Aof.Fsync.valueOf(value.toUpperCase(Locale.ROOT));
                case "--dir" -> dir = Path.of(value);
                case "--io" -> io = Io.valueOf(value.toUpperCase(Locale.ROOT));
                default -> throw new IllegalArgumentException("unknown option " + name);
            }
        }
        return new Config(port, adminPort, appendOnly, fsync, dir, io, replicaOfHost, replicaOfPort);
    }

    private static boolean yesNo(String name, String value) {
        if (!value.equals("yes") && !value.equals("no")) {
            throw new IllegalArgumentException(name + " takes yes or no");
        }
        return value.equals("yes");
    }
}
