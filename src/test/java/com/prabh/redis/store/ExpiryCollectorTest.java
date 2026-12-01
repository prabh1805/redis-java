package com.prabh.redis.store;

import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

class ExpiryCollectorTest {

    private static final long NOW = 1_764_000_000_000L;

    // `dead` keys already expired, `alive` keys good for another minute
    private static Keyspace keyspaceWith(int dead, int alive) {
        Keyspace keyspace = new Keyspace(() -> NOW);
        for (int i = 0; i < dead + alive; i++) {
            Key key = new Key(("k" + i).getBytes());
            keyspace.set(key, new StringValue("v".getBytes()));
            keyspace.setExpiry(key, i < dead ? NOW - 1 : NOW + 60_000);
        }
        return keyspace;
    }

    // the whole point: with nothing due, a cycle looks at one sample of 20 and stops
    @Test
    void nothingDueMeansOneSampleAndNothingRemoved() {
        Keyspace keyspace = keyspaceWith(0, 100_000);
        ExpiryCollector collector = new ExpiryCollector(keyspace, new SplittableRandom(1));
        assertEquals(0, collector.runCycle());
        assertEquals(100_000, keyspace.size());
    }

    @Test
    void allDeadKeepsGoingUntilTheyAreGone() {
        Keyspace keyspace = keyspaceWith(2_000, 0);
        ExpiryCollector collector = new ExpiryCollector(keyspace, new SplittableRandom(1));
        assertEquals(2_000, collector.runCycle());
        assertEquals(0, keyspace.size());
    }

    // sampling never promises every dead key is gone: it stops once a sample is three-quarters
    // alive. what it does promise is that dead keys can't pile up past roughly a quarter
    @Test
    void aMixLeavesAtMostAboutAQuarterDeadAndNeverTouchesLiveKeys() {
        Keyspace keyspace = keyspaceWith(6_000, 4_000);
        ExpiryCollector collector = new ExpiryCollector(keyspace, new SplittableRandom(42));
        for (int cycle = 0; cycle < 100; cycle++) {
            collector.runCycle();
        }
        int deadLeft = keyspace.size() - 4_000;
        assertTrue(deadLeft >= 0);
        double deadShare = deadLeft / (double) keyspace.keysWithTtl();
        assertTrue(deadShare < 0.30, "dead share " + deadShare);
        for (int i = 6_000; i < 10_000; i++) {
            assertTrue(keyspace.exists(new Key(("k" + i).getBytes())));
        }
    }

    @Test
    void runsOnItsOwnThreadTenTimesASecond() throws Exception {
        Keyspace keyspace = keyspaceWith(1_000, 0);
        ExpiryCollector collector = new ExpiryCollector(keyspace);
        collector.start();
        try {
            long giveUp = System.nanoTime() + 2_000_000_000L;
            while (sizeUnderLock(keyspace) > 0 && System.nanoTime() < giveUp) {
                Thread.sleep(20);
            }
        } finally {
            collector.stop();
        }
        assertEquals(0, keyspace.size());
    }

    // the key table isn't thread safe, so read it the way everything else does - holding the lock
    private static int sizeUnderLock(Keyspace keyspace) {
        keyspace.lock().lock();
        try {
            return keyspace.size();
        } finally {
            keyspace.lock().unlock();
        }
    }
}
