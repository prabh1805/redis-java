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

    public boolean delete(Key key){
        return data.remove(key) != null;
    }

    public boolean exists(Key key){
        return data.containsKey(key);
    }
}