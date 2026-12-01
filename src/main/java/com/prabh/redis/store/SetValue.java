package com.prabh.redis.store;

import com.prabh.redis.util.Numbers;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

public class SetValue implements Value {

    private final LinkedHashSet<Key> members = new LinkedHashSet<>();

    // fake redis's intset so SMEMBERS order matches: sorted while all ints, appended after
    private boolean allIntegers = true;

    // set-max-intset-entries
    private static final int INTSET_MAX = 512;

    @Override
    public Type type() {
        return Type.SET;
    }

    public boolean add(byte[] member) {
        Key key = new Key(member);
        if (members.contains(key)) {
            return false;
        }
        if (allIntegers && (members.size() >= INTSET_MAX || Numbers.parseLong(member) == null)) {
            List<Key> sorted = sortedByNumber();
            members.clear();
            members.addAll(sorted);
            allIntegers = false;
        }
        members.add(key);
        return true;
    }

    public boolean remove(byte[] member) {
        return members.remove(new Key(member));
    }

    public boolean contains(byte[] member) {
        return members.contains(new Key(member));
    }

    public boolean isEmpty() {
        return members.isEmpty();
    }

    public int size() {
        return members.size();
    }

    public List<byte[]> members(int limit) {
        List<byte[]> all = allIntegers ? members() : null;
        if (all != null) {
            return all.subList(0, Math.min(limit, all.size()));
        }
        List<byte[]> result = new ArrayList<>();
        for (Key key : members) {
            if (result.size() >= limit) {
                break;
            }
            result.add(key.bytes());
        }
        return result;
    }

    public List<byte[]> members() {
        List<byte[]> result = new ArrayList<>(members.size());
        for (Key key : allIntegers ? sortedByNumber() : members) {
            result.add(key.bytes());
        }
        return result;
    }

    private List<Key> sortedByNumber() {
        List<Key> sorted = new ArrayList<>(members);
        sorted.sort(Comparator.comparingLong(key -> Numbers.parseLong(key.bytes())));
        return sorted;
    }
}
