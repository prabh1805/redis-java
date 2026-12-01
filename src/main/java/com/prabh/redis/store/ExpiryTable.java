package com.prabh.redis.store;

import java.util.Arrays;
import java.util.HashMap;

// key -> deadline, laid out so the collector can grab a random entry in O(1): a plain map can't do
// that, so the keys and deadlines also sit in arrays and the map points at their slot.
// removing swaps the last entry into the hole. not thread safe - callers hold the keyspace lock
final class ExpiryTable {
    private static final int MIN_CAPACITY = 16;

    private final HashMap<Key, Integer> slots = new HashMap<>();
    private Key[] keys = new Key[MIN_CAPACITY];
    private long[] deadlines = new long[MIN_CAPACITY];
    private int size;

    int size() {
        return size;
    }

    Long get(Key key) {
        Integer slot = slots.get(key);
        return slot == null ? null : deadlines[slot];
    }

    void put(Key key, long deadline) {
        Integer slot = slots.get(key);
        if (slot != null) {
            deadlines[slot] = deadline;
            return;
        }
        if (size == keys.length) {
            resize(keys.length * 2);
        }
        keys[size] = key;
        deadlines[size] = deadline;
        slots.put(key, size);
        size++;
    }

    boolean remove(Key key) {
        Integer slot = slots.remove(key);
        if (slot == null) {
            return false;
        }
        size--;
        if (slot != size) {
            keys[slot] = keys[size];
            deadlines[slot] = deadlines[size];
            slots.put(keys[slot], slot);
        }
        keys[size] = null;
        // give memory back after a big wave expires, but not on every little dip
        if (keys.length > MIN_CAPACITY && size < keys.length / 4) {
            resize(Math.max(MIN_CAPACITY, keys.length / 2));
        }
        return true;
    }

    Key keyAt(int slot) {
        return keys[slot];
    }

    long deadlineAt(int slot) {
        return deadlines[slot];
    }

    private void resize(int capacity) {
        keys = Arrays.copyOf(keys, capacity);
        deadlines = Arrays.copyOf(deadlines, capacity);
    }
}
