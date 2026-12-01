package com.prabh.redis.store;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ExpiryTableTest {

    private static Key key(int i) {
        return new Key(("k" + i).getBytes());
    }

    @Test
    void putGetRemove() {
        ExpiryTable table = new ExpiryTable();
        table.put(key(1), 100);
        table.put(key(2), 200);
        assertEquals(100L, table.get(key(1)));
        assertEquals(2, table.size());

        table.put(key(1), 150);
        assertEquals(150L, table.get(key(1)));
        assertEquals(2, table.size());

        assertTrue(table.remove(key(1)));
        assertFalse(table.remove(key(1)));
        assertNull(table.get(key(1)));
        assertEquals(200L, table.get(key(2)));
        assertEquals(1, table.size());
    }

    // removal swaps the last entry into the hole - every slot has to keep pointing at the right key
    @Test
    void randomPutsAndRemovesAgreeWithAPlainMap() {
        ExpiryTable table = new ExpiryTable();
        Map<Key, Long> model = new HashMap<>();
        Random random = new Random(3);
        for (int step = 0; step < 50_000; step++) {
            Key k = key(random.nextInt(2_000));
            if (random.nextInt(3) == 0) {
                assertEquals(model.remove(k) != null, table.remove(k));
            } else {
                long deadline = random.nextLong();
                table.put(k, deadline);
                model.put(k, deadline);
            }
        }
        assertEquals(model.size(), table.size());
        Set<Key> seen = new HashSet<>();
        for (int slot = 0; slot < table.size(); slot++) {
            Key k = table.keyAt(slot);
            assertTrue(seen.add(k), "a key sits in two slots");
            assertEquals(model.get(k), table.deadlineAt(slot));
            assertEquals(model.get(k), table.get(k));
        }
    }

    @Test
    void growsAndShrinksBackAfterAWaveIsRemoved() {
        ExpiryTable table = new ExpiryTable();
        for (int i = 0; i < 100_000; i++) {
            table.put(key(i), i);
        }
        for (int i = 0; i < 99_990; i++) {
            table.remove(key(i));
        }
        assertEquals(10, table.size());
        for (int i = 99_990; i < 100_000; i++) {
            assertEquals((long) i, table.get(key(i)));
        }
    }
}
