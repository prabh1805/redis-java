package com.prabh.redis.store;

import java.util.Arrays;
import java.util.Objects;

public class Key {

    // not copied on purpose, it's the hot path. never mutate an array once it's in a Key
    private final byte[] key;

    public Key(byte[] key) {
        this.key = key;
    }

    public byte[] bytes() {
        return key;
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) return false;
        Key key1 = (Key) o;
        return Objects.deepEquals(key, key1.key);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(key);
    }

}
