package com.prabh.redis.store;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SetValueTest {

    private static SetValue setOf(String... members) {
        SetValue set = new SetValue();
        for (String m : members) {
            set.add(m.getBytes());
        }
        return set;
    }

    private static List<String> strings(SetValue set) {
        List<String> out = new ArrayList<>();
        for (byte[] m : set.members()) {
            out.add(new String(m));
        }
        return out;
    }

    @Test
    void addSaysWhetherTheMemberWasNew() {
        SetValue set = new SetValue();
        assertTrue(set.add("a".getBytes()));
        assertFalse(set.add("a".getBytes()));
    }

    @Test
    void removeAndContains() {
        SetValue set = setOf("a", "b");
        assertTrue(set.contains("a".getBytes()));
        assertTrue(set.remove("a".getBytes()));
        assertFalse(set.remove("a".getBytes()));
        assertFalse(set.contains("a".getBytes()));
        assertTrue(set.remove("b".getBytes()));
        assertTrue(set.isEmpty());
    }

    // all of the orders below are what real redis 8 printed for the same SADDs

    @Test
    void stringsComeBackInInsertionOrder() {
        assertEquals(List.of("c", "a", "b"), strings(setOf("c", "a", "b")));
    }

    @Test
    void allIntegerSetsComeBackSortedNumerically() {
        assertEquals(List.of("-5", "10", "20", "30"), strings(setOf("30", "10", "20", "-5")));
    }

    @Test
    void firstNonIntegerKeepsTheSortedOrderAndAppendsAfterIt() {
        SetValue set = setOf("30", "10", "20", "-5");
        set.add("x".getBytes());
        set.add("1".getBytes());
        assertEquals(List.of("-5", "10", "20", "30", "x", "1"), strings(set));
    }

    @Test
    void aStringFirstMeansInsertionOrderEvenForLaterIntegers() {
        assertEquals(List.of("b", "a", "3", "1", "2"), strings(setOf("b", "a", "3", "1", "2")));
    }

    @Test
    void nonCanonicalNumbersDoNotCountAsIntegers() {
        assertEquals(List.of("5", "01", "-0", "3"), strings(setOf("5", "01", "-0", "3")));
    }

    @Test
    void sixtyFourBitBoundsSortCorrectly() {
        assertEquals(List.of("-9223372036854775808", "0", "9223372036854775807"),
                strings(setOf("9223372036854775807", "-9223372036854775808", "0")));
    }

    @Test
    void stopsSortingPast512IntegersLikeRedisStopsUsingAnIntset() {
        SetValue set = new SetValue();
        for (int i = 600; i > 0; i--) {
            set.add(Integer.toString(i).getBytes());
        }
        List<String> members = strings(set);
        // first 512 got laid out sorted when it stopped being an intset, the rest appended
        assertEquals("89", members.get(0));
        assertEquals("600", members.get(511));
        assertEquals("88", members.get(512));
        assertEquals(600, members.size());
    }

    @Test
    void membersAreBinarySafe() {
        SetValue set = new SetValue();
        set.add(new byte[]{(byte) 0xFF});
        set.add(new byte[]{(byte) 0xFF, 0x00});
        assertTrue(set.contains(new byte[]{(byte) 0xFF, 0x00}));
        assertFalse(set.contains(new byte[]{0x00}));
        assertEquals(2, set.members().size());
    }
}
