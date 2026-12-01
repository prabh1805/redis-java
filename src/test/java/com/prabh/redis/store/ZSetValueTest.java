package com.prabh.redis.store;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ZSetValueTest {

    private static String members(List<ScoredMember> entries) {
        StringBuilder sb = new StringBuilder();
        for (ScoredMember e : entries) {
            sb.append(new String(e.member()));
        }
        return sb.toString();
    }

    @Test
    void addSaysWhetherTheMemberIsNew() {
        ZSetValue z = new ZSetValue();
        assertTrue(z.add("a".getBytes(), 1));
        assertFalse(z.add("a".getBytes(), 5));
        assertEquals(5.0, z.score("a".getBytes()));
    }

    @Test
    void updatingAScoreMovesTheMemberInTheOrdering() {
        ZSetValue z = new ZSetValue();
        z.add("a".getBytes(), 1);
        z.add("b".getBytes(), 2);
        z.add("a".getBytes(), 9);
        assertEquals("ba", members(z.range(0, -1)));
        assertEquals("a", members(z.rangeByScore(9, false, 9, false, 0, -1)));
        assertEquals("", members(z.rangeByScore(1, false, 1, false, 0, -1)));
        assertEquals(2, z.size());
    }

    @Test
    void removeKeepsTheMapAndTheSkipListInStep() {
        ZSetValue z = new ZSetValue();
        z.add("a".getBytes(), 1);
        z.add("b".getBytes(), 2);
        z.add("c".getBytes(), 2);
        assertTrue(z.remove("b".getBytes()));
        assertFalse(z.remove("b".getBytes()));
        assertNull(z.score("b".getBytes()));
        assertEquals("ac", members(z.range(0, -1)));
        assertEquals("c", members(z.rangeByScore(2, false, 2, false, 0, -1)));
        assertEquals(2, z.size());
        z.remove("a".getBytes());
        z.remove("c".getBytes());
        assertTrue(z.isEmpty());
        assertEquals("", members(z.range(0, -1)));
    }

    @Test
    void negativeZeroIsStoredAsZero() {
        ZSetValue z = new ZSetValue();
        z.add("m".getBytes(), -0.0);
        assertEquals(0.0, z.score("m".getBytes()));
        assertFalse(1 / z.score("m".getBytes()) < 0);
    }

    @Test
    void rangeUsesListIndexRules() {
        ZSetValue z = new ZSetValue();
        for (String m : new String[]{"a", "b", "c", "d", "e"}) {
            z.add(m.getBytes(), m.charAt(0));
        }
        assertEquals("de", members(z.range(-2, -1)));
        assertEquals("", members(z.range(3, 1)));
        assertEquals("bcde", members(z.range(1, 100)));
        assertEquals("ab", members(z.range(-100, 1)));
        assertEquals("abcde", members(z.range(Long.MIN_VALUE, Long.MAX_VALUE)));
        assertEquals("", members(z.range(Long.MAX_VALUE, Long.MAX_VALUE)));
    }
}
