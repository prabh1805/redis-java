package com.prabh.redis.persistence;

import com.prabh.redis.store.HashValue;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.ListValue;
import com.prabh.redis.store.ScoredMember;
import com.prabh.redis.store.SetValue;
import com.prabh.redis.store.StringValue;
import com.prabh.redis.store.ZSetValue;
import com.prabh.redis.util.Numbers;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

// BGREWRITEAOF: replace the ever-growing log with the fewest commands that rebuild today's data.
//
// redis forks and lets the child write from a copy-on-write view. java can't fork, so the data is
// frozen by serializing all of it while holding the keyspace lock - that's the pause - and the
// slow part, writing the file, happens afterwards on another thread while clients carry on
public class AofRewriter {
    // redis's AOF_REWRITE_ITEMS_PER_CMD: big collections are rebuilt 64 items per command
    static final int ITEMS_PER_COMMAND = 64;

    private final Keyspace keyspace;
    private final Aof aof;          // null when appendonly is off - then it just writes a fresh file
    private final Path path;
    private final AtomicBoolean running = new AtomicBoolean();

    public AofRewriter(Keyspace keyspace, Aof aof, Path path) {
        this.keyspace = keyspace;
        this.aof = aof;
        this.path = path;
    }

    // false if one is already going
    public boolean start() {
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        byte[] frozen;
        try {
            frozen = freeze();
        } catch (RuntimeException e) {
            running.set(false);
            throw e;
        }
        Thread.ofPlatform().name("aof-rewrite").start(() -> {
            try {
                complete(frozen);
            } catch (IOException e) {
                System.err.println("aof rewrite failed: " + e.getMessage());
                if (aof != null) {
                    aof.abortRewrite();
                }
            } finally {
                running.set(false);
            }
        });
        return true;
    }

    public boolean running() {
        return running.get();
    }

    // step 1, the pause: under the lock, the data as commands, and the AOF starts keeping new writes
    byte[] freeze() {
        long start = System.nanoTime();
        keyspace.lock().lock();
        try {
            byte[] dump = dump(keyspace);
            if (aof != null) {
                aof.startRewrite();
            }
            System.out.printf("aof rewrite: froze %d keys (%d KB) in %d ms with the keyspace locked%n",
                    keyspace.size(), dump.length / 1024, (System.nanoTime() - start) / 1_000_000);
            return dump;
        } finally {
            keyspace.lock().unlock();
        }
    }

    // step 2, in the background: write it out, then swap it in with the writes since the freeze
    void complete(byte[] frozen) throws IOException {
        long start = System.nanoTime();
        Path temp = path.resolveSibling(path.getFileName() + ".rewrite");
        try (FileOutputStream out = new FileOutputStream(temp.toFile())) {
            out.write(frozen);
            out.getChannel().force(false);
        }
        if (aof != null) {
            aof.finishRewrite(temp);
        } else {
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }
        System.out.printf("aof rewrite: done, %d KB written in %d ms off the lock%n",
                Files.size(path) / 1024, (System.nanoTime() - start) / 1_000_000);
    }

    // every live key as the commands that rebuild it. caller holds the lock
    static byte[] dump(Keyspace keyspace) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        keyspace.scan(0, Integer.MAX_VALUE, (key, value) -> {
            byte[] k = key.bytes();
            switch (value) {
                case StringValue s -> write(out, List.of("SET".getBytes(), k, s.bytes()));
                case ListValue l -> batches(out, "RPUSH", k, l.range(0, -1), 1);
                case HashValue h -> batches(out, "HSET", k, h.fieldsAndValues(), 2);
                case SetValue s -> batches(out, "SADD", k, s.members(), 1);
                case ZSetValue z -> {
                    List<byte[]> scoresAndMembers = new ArrayList<>();
                    for (ScoredMember m : z.range(0, -1)) {
                        scoresAndMembers.add(Numbers.formatScore(m.score()).getBytes());
                        scoresAndMembers.add(m.member());
                    }
                    batches(out, "ZADD", k, scoresAndMembers, 2);
                }
                default -> throw new IllegalStateException("unknown value " + value);
            }
            Long deadline = keyspace.expiry(key);
            if (deadline != null) {
                write(out, List.of("PEXPIREAT".getBytes(), k, Long.toString(deadline).getBytes()));
            }
        });
        return out.toByteArray();
    }

    // `items` holds groups of `width` (1 for members, 2 for field/value or score/member)
    private static void batches(ByteArrayOutputStream out, String command, byte[] key, List<byte[]> items, int width) {
        int perCommand = ITEMS_PER_COMMAND * width;
        for (int from = 0; from < items.size(); from += perCommand) {
            List<byte[]> args = new ArrayList<>();
            args.add(command.getBytes());
            args.add(key);
            args.addAll(items.subList(from, Math.min(from + perCommand, items.size())));
            write(out, args);
        }
    }

    private static void write(ByteArrayOutputStream out, List<byte[]> command) {
        out.writeBytes(Aof.encode(command));
    }
}
