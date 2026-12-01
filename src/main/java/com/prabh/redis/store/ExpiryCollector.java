package com.prabh.redis.store;

import java.util.SplittableRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.random.RandomGenerator;

// lazy expiry never frees a key nobody reads again, so this runs 10 times a second and samples
// for dead keys the way redis does (activeExpireCycle):
//   look at 20 random keys with a TTL, delete the expired ones,
//   and if more than 10% were expired, there are probably plenty more - go again.
// (it was 25%, the classic rule. redis 6+ uses 10% by default, and under churn 10% left about a third
// less garbage behind - phase 3 measured it, RJ-51 switched)
// a mostly-alive sample means it's not worth looking further, so the cost follows how many keys
// are actually dying, not how many have a TTL. the earlier version scanned them all, every time
public class ExpiryCollector {
    private static final long INTERVAL_MS = 100;
    private static final int SAMPLE = 20;
    // redis gives the slow cycle 25% of each tick
    private static final long BUDGET_NANOS = 25_000_000;
    // checking the clock every round would cost more than the round, redis checks every 16
    private static final int CLOCK_CHECK_EVERY = 16;
    private static final long REPORT_EVERY_MS = 5_000;

    private final Keyspace keyspace;
    private final RandomGenerator random;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            runnable -> Thread.ofPlatform().daemon().name("expiry").unstarted(runnable));

    // only touched by the timer thread
    private int cycles;
    private int outOfTime;
    private long totalNanos;
    private long maxNanos;
    private long removed;
    private long windowStart = System.nanoTime();

    public ExpiryCollector(Keyspace keyspace) {
        this(keyspace, new SplittableRandom());
    }

    // tests pass a seeded random so the sampling is repeatable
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

    // one cycle, holding the lock throughout like redis's single thread would. returns keys removed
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

    // one line every 5s, only when there was something worth saying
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
