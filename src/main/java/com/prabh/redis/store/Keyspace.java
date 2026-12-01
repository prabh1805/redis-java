package com.prabh.redis.store;

import java.util.concurrent.ConcurrentHashMap;

public class Keyspace {
    private final ConcurrentHashMap<Key, Value> data = new ConcurrentHashMap<>();

    public void set(Key key, Value value) {
        data.put(key, value);
    }

    public Value get(Key key) {
        return data.get(key);
    }

    /**
     * The value at {@code key}, or null if there is none.
     *
     * @throws WrongTypeException if the key holds a value of another type
     */
    public Value get(Key key, Type expected) {
        Value value = data.get(key);
        if (value != null && value.type() != expected) {
            throw new WrongTypeException();
        }
        return value;
    }

    public boolean delete(Key key){
        return data.remove(key) != null;
    }

    public boolean exists(Key key){
        return data.containsKey(key);
    }
}
