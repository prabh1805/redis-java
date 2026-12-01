package com.prabh.redis.store;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class KeyTableTest {

    @Test
    void randomPutsAndRemovesAgreeWithAPlainMap() {
        KeyTable table = new KeyTable();
        Map<Key, Value> model = new HashMap<>();
        Random random = new Random(11);
        for (int step = 0; step < 50_000; step++) {
            Key k = new Key(("k" + random.nextInt(2_000)).getBytes());
            if (random.nextInt(3) == 0) {
                assertSame(model.remove(k), table.remove(k));
            } else {
                Value v = new StringValue(new byte[]{(byte) step});
                table.put(k, v);
                model.put(k, v);
            }
        }
        assertEquals(model.size(), table.size());
        Set<Key> seen = new HashSet<>();
        for (int slot = 0; slot < table.size(); slot++) {
            assertTrue(seen.add(table.keyAt(slot)), "a key sits in two slots");
            assertSame(model.get(table.keyAt(slot)), table.valueAt(slot));
            assertSame(model.get(table.keyAt(slot)), table.get(table.keyAt(slot)));
        }
    }
}
