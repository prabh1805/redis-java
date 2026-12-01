package com.prabh.redis.store;

import java.util.Arrays;
import java.util.Objects;

public class Key {

    // not copied, on purpose. every command builds Keys just to look things up, and the parser hands
    // each command freshly allocated arrays nobody else holds, so a copy would double the garbage on
    // the hottest path to guard against a write that can't happen. rule: never mutate an array after
    // it's been wrapped in a Key, and don't mutate what bytes() hands back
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
