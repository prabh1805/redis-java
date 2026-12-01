package com.prabh.redis.store;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

// lazy expiry never frees a key nobody reads again. this runs in the background, 10 times a second,
// and clears them out. naive on purpose: every run scans every key with a TTL while holding the
// keyspace lock, so no client gets anything done until it's finished
public class ExpiryCollector {
    private static final long INTERVAL_MS = 100;
    private static final long REPORT_EVERY_MS = 5_000;

    private final Keyspace keyspace;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            runnable -> Thread.ofPlatform().daemon().name("expiry").unstarted(runnable));

    // only touched by the timer thread
    private int sweeps;
    private long totalNanos;
    private long maxNanos;
    private long removed;
    private long windowStart = System.nanoTime();

    public ExpiryCollector(Keyspace keyspace) {
        this.keyspace = keyspace;
    }

    public void start() {
        timer.scheduleWithFixedDelay(this::sweep, INTERVAL_MS, INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    public void stop() {
        timer.shutdownNow();
    }

    private void sweep() {
        long start = System.nanoTime();
        keyspace.lock().lock();
        try {
            removed += keyspace.sweepExpired();
        } finally {
            keyspace.lock().unlock();
        }
        long took = System.nanoTime() - start;
        sweeps++;
        totalNanos += took;
        maxNanos = Math.max(maxNanos, took);
        report();
    }

    // one line every 5s, only when there was something worth saying
    private void report() {
        long now = System.nanoTime();
        if (now - windowStart < REPORT_EVERY_MS * 1_000_000) {
            return;
        }
        long avgMicros = totalNanos / sweeps / 1000;
        if (removed > 0 || avgMicros >= 1000) {
            System.out.printf("expiry: %d sweeps, avg %.1f ms, max %.1f ms, removed %d keys%n",
                    sweeps, avgMicros / 1000.0, maxNanos / 1_000_000.0, removed);
        }
        sweeps = 0;
        totalNanos = 0;
        maxNanos = 0;
        removed = 0;
        windowStart = now;
    }
}
