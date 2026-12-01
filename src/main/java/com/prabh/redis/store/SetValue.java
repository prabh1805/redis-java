package com.prabh.redis.store;

import com.prabh.redis.util.Numbers;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

public class SetValue implements Value {

    private final LinkedHashSet<Key> members = new LinkedHashSet<>();

    // redis stores an all-integer set as a sorted intset, so SMEMBERS comes back in numeric order.
    // the first non-integer turns it into a listpack: sorted order kept, new members appended after.
    // copying that here so SMEMBERS lines up with real redis for small sets
    private boolean allIntegers = true;

    // redis's set-max-intset-entries default. past this it stops being an intset, and so do we
    private static final int INTSET_MAX = 512;

    @Override
    public Type type() {
        return Type.SET;
    }

    // true if it wasn't there already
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

    // the first `limit` members in SMEMBERS order. sorting only happens while it's a small intset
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
