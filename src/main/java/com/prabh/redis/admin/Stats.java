package com.prabh.redis.admin;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

// counters bumped while commands run, so reading stats never has to look at the keyspace
public class Stats {
    private final long startedAt = System.currentTimeMillis();
    private final AtomicLong commands = new AtomicLong();
    private final AtomicInteger clients = new AtomicInteger();

    // ops/sec is the change in `commands` over the last second, worked out by a timer
    private volatile long opsPerSec;
    private long lastCount;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            runnable -> Thread.ofPlatform().daemon().name("stats").unstarted(runnable));

    public void start() {
        timer.scheduleAtFixedRate(this::sample, 1, 1, TimeUnit.SECONDS);
    }

    public void stop() {
        timer.shutdownNow();
    }

    void sample() {
        long now = commands.get();
        opsPerSec = now - lastCount;
        lastCount = now;
    }

    public void commandProcessed() {
        commands.incrementAndGet();
    }

    public void clientConnected() {
        clients.incrementAndGet();
    }

    public void clientDisconnected() {
        clients.decrementAndGet();
    }

    public long commandsProcessed() {
        return commands.get();
    }

    public int connectedClients() {
        return clients.get();
    }

    public long opsPerSec() {
        return opsPerSec;
    }

    public long uptimeSeconds() {
        return (System.currentTimeMillis() - startedAt) / 1000;
    }
}
