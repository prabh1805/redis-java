package com.prabh.redis.store;

import java.util.HashMap;
import java.util.List;

// two structures kept in step: the skip list for anything ordered, the map for member -> score in O(1)
public class ZSetValue implements Value {

    private final HashMap<Key, Double> scores = new HashMap<>();
    private final SkipList ordered = new SkipList();

    @Override
    public Type type() {
        return Type.ZSET;
    }

    // true if the member is new. an existing member just moves to its new score
    public boolean add(byte[] member, double score) {
        // -0 and 0 are the same score; small zsets in redis read back as "0", so store 0
        score += 0.0;
        Key key = new Key(member);
        Double old = scores.get(key);
        if (old == null) {
            scores.put(key, score);
            ordered.insert(score, member);
            return true;
        }
        if (old != score) {
            ordered.delete(old, member);
            ordered.insert(score, member);
            scores.put(key, score);
        }
        return false;
    }

    public Double score(byte[] member) {
        return scores.get(new Key(member));
    }

    public boolean remove(byte[] member) {
        Double score = scores.remove(new Key(member));
        if (score == null) {
            return false;
        }
        ordered.delete(score, member);
        return true;
    }

    public long size() {
        return ordered.length();
    }

    public boolean isEmpty() {
        return scores.isEmpty();
    }

    // ZRANGE index rules, same as LRANGE: negatives count from the end, clamp, stop inclusive
    public List<ScoredMember> range(long start, long stop) {
        long size = ordered.length();
        if (start < 0) {
            start = Math.max(size + start, 0);
        }
        if (stop < 0) {
            stop = size + stop;
        }
        if (stop >= size) {
            stop = size - 1;
        }
        if (start > stop) {
            return List.of();
        }
        return ordered.byRank(start, stop);
    }

    public List<ScoredMember> rangeByScore(double min, boolean minExclusive, double max, boolean maxExclusive,
                                           long offset, long count) {
        return ordered.byScore(min, minExclusive, max, maxExclusive, offset, count);
    }
}
