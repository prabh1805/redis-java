package com.prabh.redis.store;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ListValueTest {

    private ListValue list;

    @BeforeEach
    void setUp() {
        // y z a b c d e - same list the redis probe used
        list = new ListValue();
        for (String s : new String[]{"a", "b", "c", "d", "e"}) {
            list.pushRight(s.getBytes());
        }
        list.pushLeft("z".getBytes());
        list.pushLeft("y".getBytes());
    }

    private static String join(List<byte[]> items) {
        List<String> strings = new ArrayList<>();
        for (byte[] item : items) {
            strings.add(new String(item));
        }
        return String.join("", strings);
    }

    // expected values copied from real redis on the same list
    @ParameterizedTest(name = "range({0}, {1}) = \"{2}\"")
    @CsvSource(value = {
            "0, -1, yzabcde",
            "-3, -1, cde",
            "-100, 100, yzabcde",
            "3, 1, ''",
            "5, 5, d",
            "7, 10, ''",
            "-1, -3, ''",
            "0, 0, y",
            "1, -100, ''",
            "6, 6, e",
            "-7, -7, y",
            "-8, 0, y",
            "9223372036854775807, -9223372036854775808, ''",
            "-9223372036854775808, 9223372036854775807, yzabcde",
    })
    void rangeFollowsRedisIndexRules(long start, long stop, String expected) {
        assertEquals(expected, join(list.range(start, stop)));
    }

    @Test
    void popsFromBothEnds() {
        assertEquals("y", new String(list.popLeft()));
        assertEquals("e", new String(list.popRight()));
        assertEquals(5, list.size());
    }

    @Test
    void popOnAnEmptyListIsNull() {
        ListValue empty = new ListValue();
        assertNull(empty.popLeft());
        assertNull(empty.popRight());
        assertTrue(empty.isEmpty());
    }

    @Test
    void keepsBinaryElementsAsIs() {
        ListValue l = new ListValue();
        byte[] binary = {(byte) 0xFF, 0x00, '\r', '\n'};
        l.pushRight(binary);
        l.pushRight(new byte[0]);

        assertArrayEquals(binary, l.range(0, 0).get(0));
        assertEquals(0, l.range(1, 1).get(0).length);
    }
}
