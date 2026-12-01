package com.prabh.redis.store;

import java.util.SplittableRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.random.RandomGenerator;

// active expiry like redis: 10x a second sample 20 keys with a TTL, delete the dead ones,
// go again if more than 10% were dead
public class ExpiryCollector {
    private static final long INTERVAL_MS = 100;
    private static final int SAMPLE = 20;
    private static final long BUDGET_NANOS = 25_000_000;
    // clock check every 16 rounds like redis
    private static final int CLOCK_CHECK_EVERY = 16;
    private static final long REPORT_EVERY_MS = 5_000;

    private final Keyspace keyspace;
    private final RandomGenerator random;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            runnable -> Thread.ofPlatform().daemon().name("expiry").unstarted(runnable));

    private int cycles;
    private int outOfTime;
    private long totalNanos;
    private long maxNanos;
    private long removed;
    private long windowStart = System.nanoTime();

    public ExpiryCollector(Keyspace keyspace) {
        this(keyspace, new SplittableRandom());
    }

    ExpiryCollector(Keyspace keyspace, RandomGenerator random) {
        this.keyspace = keyspace;
        this.random = random;
    }

    public void start() {
        timer.scheduleWithFixedDelay(this::tick, INTERVAL_MS, INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    public void stop() {
        timer.shutdownNow();
    }

    int runCycle() {
        long start = System.nanoTime();
        int removedNow = 0;
        keyspace.lock().lock();
        try {
            for (int round = 1; ; round++) {
                int sampled = Math.min(SAMPLE, keyspace.keysWithTtl());
                if (sampled == 0) {
                    break;
                }
                int expired = keyspace.expireRandomKeys(sampled, random);
                removedNow += expired;
                if (expired * 10 <= sampled) {
                    break;
                }
                if (round % CLOCK_CHECK_EVERY == 0 && System.nanoTime() - start > BUDGET_NANOS) {
                    outOfTime++;
                    break;
                }
            }
        } finally {
            keyspace.lock().unlock();
        }
        return removedNow;
    }

    private void tick() {
        long start = System.nanoTime();
        removed += runCycle();
        long took = System.nanoTime() - start;
        cycles++;
        totalNanos += took;
        maxNanos = Math.max(maxNanos, took);
        report();
    }

    private void report() {
        long now = System.nanoTime();
        if (now - windowStart < REPORT_EVERY_MS * 1_000_000) {
            return;
        }
        long avgMicros = totalNanos / cycles / 1000;
        if (removed > 0 || avgMicros >= 1000) {
            System.out.printf("expiry: %d cycles, avg %.2f ms, max %.2f ms, %d hit the time budget, removed %d keys%n",
                    cycles, avgMicros / 1000.0, maxNanos / 1_000_000.0, outOfTime, removed);
        }
        cycles = 0;
        outOfTime = 0;
        totalNanos = 0;
        maxNanos = 0;
        removed = 0;
        windowStart = now;
    }
}
