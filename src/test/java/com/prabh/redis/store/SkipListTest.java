package com.prabh.redis.store;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

// the skip list is where an off-by-one would hide, so it gets tested on its own, not just via commands
class SkipListTest {

    private SkipList list;

    @BeforeEach
    void setUp() {
        // e(-1) a(1) b(2) c(2) d(3) - same set the redis probes used
        list = new SkipList();
        list.insert(1, "a".getBytes());
        list.insert(2, "c".getBytes());
        list.insert(3, "d".getBytes());
        list.insert(-1, "e".getBytes());
        list.insert(2, "b".getBytes());
    }

    private static String members(List<ScoredMember> entries) {
        StringBuilder sb = new StringBuilder();
        for (ScoredMember e : entries) {
            sb.append(new String(e.member()));
        }
        return sb.toString();
    }

    @Test
    void keepsScoreOrderAndBreaksTiesByMember() {
        assertEquals("eabcd", members(list.byRank(0, 4)));
        assertEquals(5, list.length());
    }

    @ParameterizedTest(name = "byRank({0}, {1})")
    @CsvSource({"0, 0, e", "4, 4, d", "1, 3, abc", "2, 2, b", "3, 4, cd"})
    void byRankIsInclusive(long start, long stop, String expected) {
        assertEquals(expected, members(list.byRank(start, stop)));
    }

    // expected values copied from real redis ZRANGEBYSCORE on the same set
    @ParameterizedTest(name = "[{0}{1}, {2}{3}] limit {4} {5}")
    @CsvSource({
            "2, false, 2, false, 0, -1, bc",
            "2, true, 3, false, 0, -1, d",
            "1, true, 3, true, 0, -1, bc",
            "-Infinity, false, Infinity, false, 0, -1, eabcd",
            "-Infinity, true, Infinity, true, 0, -1, eabcd",
            "3, false, 1, false, 0, -1, ''",
            "2, true, 2, true, 0, -1, ''",
            "2, false, 2, true, 0, -1, ''",
            "-Infinity, false, Infinity, false, 1, 2, ab",
            "-Infinity, false, Infinity, false, 0, -1, eabcd",
            "-Infinity, false, Infinity, false, -1, 2, ''",
            "-Infinity, false, Infinity, false, 10, 2, ''",
            "-Infinity, false, Infinity, false, 0, 0, ''",
            "-Infinity, false, Infinity, false, 3, 9223372036854775807, cd",
            "-Infinity, false, Infinity, false, 9223372036854775807, 1, ''",
            "2, false, 3, false, 1, 1, c",
            "0, false, 0, false, 0, -1, ''",
            "3, false, Infinity, false, 0, -1, d",
            "-Infinity, false, -1, false, 0, -1, e",
            "-Infinity, false, -1, true, 0, -1, ''",
    })
    void byScoreMatchesRedis(double min, boolean minEx, double max, boolean maxEx, long offset, long count, String expected) {
        assertEquals(expected, members(list.byScore(min, minEx, max, maxEx, offset, count)));
    }

    @Test
    void deleteNeedsTheExactScoreAndMember() {
        assertFalse(list.delete(2, "a".getBytes()));
        assertFalse(list.delete(1, "zz".getBytes()));
        assertTrue(list.delete(2, "b".getBytes()));
        assertFalse(list.delete(2, "b".getBytes()));
        assertEquals("eacd", members(list.byRank(0, 3)));
        assertEquals(4, list.length());
    }

    @Test
    void tiesUseUnsignedByteOrder() {
        SkipList ties = new SkipList();
        for (byte[] m : new byte[][]{"b".getBytes(), "a".getBytes(), "B".getBytes(), {(byte) 0xFF}, {}, "ab".getBytes()}) {
            ties.insert(1, m);
        }
        List<ScoredMember> all = ties.byRank(0, 5);
        // "" < "B" < "a" < "ab" < "b" < 0xFF, as redis printed it
        assertEquals(0, all.get(0).member().length);
        assertEquals("B", new String(all.get(1).member()));
        assertEquals("ab", new String(all.get(3).member()));
        assertArrayEquals(new byte[]{(byte) 0xFF}, all.get(5).member());
    }

    // random inserts/deletes checked against a plain sorted list after every step.
    // byRank leans on the spans, so this is what catches a span going wrong
    @Test
    void randomOperationsAgreeWithASimpleSortedList() {
        Random random = new Random(42);
        SkipList skip = new SkipList();
        List<ScoredMember> model = new ArrayList<>();
        Comparator<ScoredMember> order = Comparator.comparingDouble(ScoredMember::score)
                .thenComparing(ScoredMember::member, Arrays::compareUnsigned);

        for (int step = 0; step < 20_000; step++) {
            byte[] member = ("m" + random.nextInt(300)).getBytes();
            int existing = indexOf(model, member);
            if (existing >= 0 && random.nextBoolean()) {
                ScoredMember gone = model.remove(existing);
                assertTrue(skip.delete(gone.score(), gone.member()));
            } else if (existing >= 0) {
                // score update = delete + insert, same as ZSetValue does it
                ScoredMember old = model.remove(existing);
                assertTrue(skip.delete(old.score(), old.member()));
                double score = random.nextInt(50);
                skip.insert(score, member);
                model.add(new ScoredMember(member, score));
            } else {
                double score = random.nextInt(50);
                skip.insert(score, member);
                model.add(new ScoredMember(member, score));
            }
            model.sort(order);

            assertEquals(model.size(), skip.length());
            if (step % 97 == 0 && !model.isEmpty()) {
                assertEquals(members(model), members(skip.byRank(0, model.size() - 1)));
                int a = random.nextInt(model.size());
                int b = a + random.nextInt(model.size() - a);
                assertEquals(members(model.subList(a, b + 1)), members(skip.byRank(a, b)));
                double lo = random.nextInt(50);
                double hi = lo + random.nextInt(10);
                int offset = random.nextInt(5);
                List<ScoredMember> inRange = model.stream().filter(e -> e.score() >= lo && e.score() <= hi).toList();
                List<ScoredMember> expected = inRange.subList(Math.min(offset, inRange.size()), Math.min(offset + 3, inRange.size()));
                assertEquals(members(expected), members(skip.byScore(lo, false, hi, false, offset, 3)));
            }
        }
    }

    private static int indexOf(List<ScoredMember> model, byte[] member) {
        for (int i = 0; i < model.size(); i++) {
            if (Arrays.equals(model.get(i).member(), member)) {
                return i;
            }
        }
        return -1;
    }
}
