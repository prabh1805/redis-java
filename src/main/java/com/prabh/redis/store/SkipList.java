package com.prabh.redis.store;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

// sorted by (score, member), members compared byte by byte like memcmp. hand rolled on purpose -
// same shape as redis's zskiplist, spans included.
final class SkipList {
    private static final int MAX_LEVEL = 32;
    private static final double P = 0.25;

    private static final class Node {
        final byte[] member;
        final double score;
        final Node[] next;
        // span[i] = how many elements next[i] jumps over. adding them up gives a node's rank,
        // which is what makes ZRANGE 1000 1010 a log n walk instead of 1000 hops
        final long[] span;

        Node(byte[] member, double score, int levels) {
            this.member = member;
            this.score = score;
            this.next = new Node[levels];
            this.span = new long[levels];
        }
    }

    private final Node head = new Node(null, 0, MAX_LEVEL);
    private int level = 1;
    private long length;

    long length() {
        return length;
    }

    // caller makes sure the member isn't in here already
    void insert(double score, byte[] member) {
        Node[] update = new Node[MAX_LEVEL];
        long[] rank = new long[MAX_LEVEL];
        Node x = head;
        for (int i = level - 1; i >= 0; i--) {
            rank[i] = i == level - 1 ? 0 : rank[i + 1];
            while (x.next[i] != null && before(x.next[i], score, member)) {
                rank[i] += x.span[i];
                x = x.next[i];
            }
            update[i] = x;
        }

        int newLevel = randomLevel();
        if (newLevel > level) {
            for (int i = level; i < newLevel; i++) {
                rank[i] = 0;
                update[i] = head;
                head.span[i] = length;
            }
            level = newLevel;
        }

        Node node = new Node(member, score, newLevel);
        for (int i = 0; i < newLevel; i++) {
            node.next[i] = update[i].next[i];
            update[i].next[i] = node;
            // rank[0] - rank[i] is how far update[i] sits behind the new node
            node.span[i] = update[i].span[i] - (rank[0] - rank[i]);
            update[i].span[i] = (rank[0] - rank[i]) + 1;
        }
        // levels above the new node now jump over one more element
        for (int i = newLevel; i < level; i++) {
            update[i].span[i]++;
        }
        length++;
    }

    boolean delete(double score, byte[] member) {
        Node[] update = new Node[MAX_LEVEL];
        Node x = head;
        for (int i = level - 1; i >= 0; i--) {
            while (x.next[i] != null && before(x.next[i], score, member)) {
                x = x.next[i];
            }
            update[i] = x;
        }
        x = x.next[0];
        if (x == null || x.score != score || !Arrays.equals(x.member, member)) {
            return false;
        }
        for (int i = 0; i < level; i++) {
            if (update[i].next[i] == x) {
                update[i].span[i] += x.span[i] - 1;
                update[i].next[i] = x.next[i];
            } else {
                update[i].span[i]--;
            }
        }
        while (level > 1 && head.next[level - 1] == null) {
            level--;
        }
        length--;
        return true;
    }

    // 0-based, inclusive, caller has already clamped to [0, length)
    List<ScoredMember> byRank(long start, long stop) {
        List<ScoredMember> result = new ArrayList<>();
        Node x = nodeAt(start + 1);
        for (long i = start; i <= stop && x != null; i++) {
            result.add(new ScoredMember(x.member, x.score));
            x = x.next[0];
        }
        return result;
    }

    // negative count = no limit, negative offset = nothing (both like redis's LIMIT)
    List<ScoredMember> byScore(double min, boolean minExclusive, double max, boolean maxExclusive,
                               long offset, long count) {
        if (offset < 0 || count == 0) {
            return List.of();
        }
        // walk to the last node below min, counting ranks as we go
        Node x = head;
        long rank = 0;
        for (int i = level - 1; i >= 0; i--) {
            while (x.next[i] != null && belowMin(x.next[i].score, min, minExclusive)) {
                rank += x.span[i];
                x = x.next[i];
            }
        }
        // the offset is skipped with spans too, so LIMIT 100000 10 doesn't walk 100000 nodes
        Node n = nodeAt(rank + 1 + offset);
        List<ScoredMember> result = new ArrayList<>();
        while (n != null && withinMax(n.score, max, maxExclusive) && (count < 0 || result.size() < count)) {
            result.add(new ScoredMember(n.member, n.score));
            n = n.next[0];
        }
        return result;
    }

    // 1-based like redis. null if there's no such rank
    private Node nodeAt(long rank) {
        if (rank < 1) {
            return null;
        }
        long traversed = 0;
        Node x = head;
        for (int i = level - 1; i >= 0; i--) {
            while (x.next[i] != null && traversed + x.span[i] <= rank) {
                traversed += x.span[i];
                x = x.next[i];
            }
            if (traversed == rank) {
                return x;
            }
        }
        return null;
    }

    private static boolean before(Node node, double score, byte[] member) {
        return node.score < score || (node.score == score && Arrays.compareUnsigned(node.member, member) < 0);
    }

    private static boolean belowMin(double score, double min, boolean exclusive) {
        return exclusive ? score <= min : score < min;
    }

    private static boolean withinMax(double score, double max, boolean exclusive) {
        return exclusive ? score < max : score <= max;
    }

    private static int randomLevel() {
        int lvl = 1;
        while (lvl < MAX_LEVEL && ThreadLocalRandom.current().nextDouble() < P) {
            lvl++;
        }
        return lvl;
    }
}
