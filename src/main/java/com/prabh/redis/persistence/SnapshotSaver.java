package com.prabh.redis.persistence;

import com.prabh.redis.store.Keyspace;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicBoolean;

// SAVE / BGSAVE. both freeze the data with the keyspace lock held (no fork in java); SAVE also
// writes the file before letting go, BGSAVE writes it on another thread
public class SnapshotSaver {
    private final Keyspace keyspace;
    private final Path path;
    private final AtomicBoolean running = new AtomicBoolean();

    public SnapshotSaver(Keyspace keyspace, Path path) {
        this.keyspace = keyspace;
        this.path = path;
    }

    public Path path() {
        return path;
    }

    // caller holds the keyspace lock (SAVE runs as a command). everyone waits for the disk too
    public void save() throws IOException {
        write(Snapshot.serialize(keyspace));
    }

    public boolean startBackground() {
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
        Thread.ofPlatform().name("bgsave").start(() -> {
            try {
                long start = System.nanoTime();
                write(frozen);
                System.out.printf("bgsave: %d KB written in %d ms off the lock%n",
                        frozen.length / 1024, (System.nanoTime() - start) / 1_000_000);
            } catch (IOException e) {
                System.err.println("bgsave failed: " + e.getMessage());
            } finally {
                running.set(false);
            }
        });
        return true;
    }

    public boolean running() {
        return running.get();
    }

    byte[] freeze() {
        long start = System.nanoTime();
        keyspace.lock().lock();
        try {
            byte[] bytes = Snapshot.serialize(keyspace);
            System.out.printf("bgsave: froze %d keys (%d KB) in %d ms with the keyspace locked%n",
                    keyspace.size(), bytes.length / 1024, (System.nanoTime() - start) / 1_000_000);
            return bytes;
        } finally {
            keyspace.lock().unlock();
        }
    }

    // temp file, fsync, rename: a crash mid-save leaves the old snapshot whole
    private void write(byte[] bytes) throws IOException {
        Path temp = path.resolveSibling(path.getFileName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(temp.toFile())) {
            out.write(bytes);
            out.getChannel().force(false);
        }
        Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
