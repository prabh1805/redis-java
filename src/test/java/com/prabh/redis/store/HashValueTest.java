package com.prabh.redis.store;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HashValueTest {

    private static List<String> strings(List<byte[]> items) {
        List<String> out = new ArrayList<>();
        for (byte[] item : items) {
            out.add(new String(item));
        }
        return out;
    }

    @Test
    void putSaysWhetherTheFieldWasNew() {
        HashValue hash = new HashValue();
        assertTrue(hash.put("f".getBytes(), "1".getBytes()));
        assertFalse(hash.put("f".getBytes(), "2".getBytes()));
        assertEquals("2", new String(hash.get("f".getBytes())));
    }

    @Test
    void fieldsComeBackInInsertionOrderAndAnUpdateKeepsItsPlace() {
        HashValue hash = new HashValue();
        hash.put("f1".getBytes(), "v1".getBytes());
        hash.put("f2".getBytes(), "v2".getBytes());
        hash.put("f1".getBytes(), "new".getBytes());
        hash.put("f3".getBytes(), "v3".getBytes());

        assertEquals(List.of("f1", "new", "f2", "v2", "f3", "v3"), strings(hash.fieldsAndValues()));
    }

    @Test
    void removeSaysWhetherAnythingWentAndEmptiesTheHash() {
        HashValue hash = new HashValue();
        hash.put("f".getBytes(), "v".getBytes());
        assertFalse(hash.remove("nope".getBytes()));
        assertTrue(hash.remove("f".getBytes()));
        assertTrue(hash.isEmpty());
        assertNull(hash.get("f".getBytes()));
    }

    @Test
    void fieldNamesAreBinarySafe() {
        HashValue hash = new HashValue();
        byte[] ff = {(byte) 0xFF};
        byte[] ffNul = {(byte) 0xFF, 0x00};
        hash.put(ff, "a".getBytes());
        hash.put(ffNul, "b".getBytes());
        hash.put(new byte[0], "c".getBytes());

        assertEquals("a", new String(hash.get(new byte[]{(byte) 0xFF})));
        assertEquals("b", new String(hash.get(new byte[]{(byte) 0xFF, 0x00})));
        assertEquals("c", new String(hash.get(new byte[0])));
        assertArrayEquals(ff, hash.fieldsAndValues().get(0));
    }
}
