package com.prabh.redis.store;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class KeyspaceScanTest {

    private static Key key(int i) {
        return new Key(("k" + i).getBytes());
    }

    private static Set<Key> fullScan(Keyspace keyspace, int count) {
        Set<Key> seen = new HashSet<>();
        long cursor = 0;
        do {
            cursor = keyspace.scan(cursor, count, (k, v) -> seen.add(k));
        } while (cursor != 0);
        return seen;
    }

    @Test
    void aFullScanReturnsEveryKey() {
        Keyspace keyspace = new Keyspace();
        for (int i = 0; i < 1000; i++) {
            keyspace.set(key(i), new StringValue("v".getBytes()));
        }
        for (int count : new int[]{1, 7, 10, 1000, 5000}) {
            assertEquals(1000, fullScan(keyspace, count).size(), "count " + count);
        }
    }

    @Test
    void anEmptyKeyspaceScansToZeroStraightAway() {
        assertEquals(0, new Keyspace().scan(0, 10, (k, v) -> fail()));
    }

    // SCAN's promise: a key that's there from the first call to the last is returned at least once,
    // however much the keyspace changes in between. hammer it with adds and removes between every batch
    @Test
    void keysPresentThroughoutAreNeverMissedWhileOthersComeAndGo() {
        Random random = new Random(21);
        for (int trial = 0; trial < 300; trial++) {
            Keyspace keyspace = new Keyspace();
            List<Integer> present = new ArrayList<>();
            int next = 0;
            for (; next < 200 + random.nextInt(200); next++) {
                keyspace.set(key(next), new StringValue("v".getBytes()));
                present.add(next);
            }
            Set<Integer> stable = new HashSet<>(present);
            Set<Key> seen = new HashSet<>();
            long cursor = 0;
            do {
                cursor = keyspace.scan(cursor, 1 + random.nextInt(20), (k, v) -> seen.add(k));
                for (int change = random.nextInt(15); change > 0; change--) {
                    if (random.nextBoolean() && !present.isEmpty()) {
                        Integer gone = present.remove(random.nextInt(present.size()));
                        keyspace.delete(key(gone));
                        stable.remove(gone);
                    } else {
                        keyspace.set(key(next), new StringValue("v".getBytes()));
                        present.add(next++);
                    }
                }
            } while (cursor != 0);
            for (int k : stable) {
                assertTrue(seen.contains(key(k)), "trial " + trial + " missed k" + k);
            }
        }
    }

    @Test
    void expiredKeysAreSkippedAndCleanedUp() {
        long now = 1_764_000_000_000L;
        Keyspace keyspace = new Keyspace(() -> now);
        for (int i = 0; i < 100; i++) {
            keyspace.set(key(i), new StringValue("v".getBytes()));
            if (i % 2 == 0) {
                keyspace.setExpiry(key(i), now - 1);
            }
        }
        Set<Key> seen = fullScan(keyspace, 7);
        assertEquals(50, seen.size());
        assertEquals(50, keyspace.size());
        for (Key k : seen) {
            assertNull(keyspace.expiry(k));
        }
    }
}
