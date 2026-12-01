package com.prabh.redis.store;

import java.util.Arrays;
import java.util.HashMap;

// the keyspace itself: key -> value, with the entries also laid out in arrays so a cursor can walk
// them (SCAN) and a slot can be picked at random. the map points at each key's slot; removing swaps
// the last entry into the hole. not thread safe - callers hold the keyspace lock
final class KeyTable {
    private static final int MIN_CAPACITY = 16;

    private final HashMap<Key, Integer> slots = new HashMap<>();
    private Key[] keys = new Key[MIN_CAPACITY];
    private Value[] values = new Value[MIN_CAPACITY];
    private int size;

    int size() {
        return size;
    }

    Value get(Key key) {
        Integer slot = slots.get(key);
        return slot == null ? null : values[slot];
    }

    boolean containsKey(Key key) {
        return slots.containsKey(key);
    }

    void put(Key key, Value value) {
        Integer slot = slots.get(key);
        if (slot != null) {
            values[slot] = value;
            return;
        }
        if (size == keys.length) {
            resize(keys.length * 2);
        }
        keys[size] = key;
        values[size] = value;
        slots.put(key, size);
        size++;
    }

    // returns what was there, or null
    Value remove(Key key) {
        Integer slot = slots.remove(key);
        if (slot == null) {
            return null;
        }
        Value old = values[slot];
        size--;
        if (slot != size) {
            keys[slot] = keys[size];
            values[slot] = values[size];
            slots.put(keys[slot], slot);
        }
        keys[size] = null;
        values[size] = null;
        if (keys.length > MIN_CAPACITY && size < keys.length / 4) {
            resize(Math.max(MIN_CAPACITY, keys.length / 2));
        }
        return old;
    }

    Key keyAt(int slot) {
        return keys[slot];
    }

    Value valueAt(int slot) {
        return values[slot];
    }

    private void resize(int capacity) {
        keys = Arrays.copyOf(keys, capacity);
        values = Arrays.copyOf(values, capacity);
    }
}
