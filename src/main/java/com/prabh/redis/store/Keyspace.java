package com.prabh.redis.store;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

public class Keyspace {
    private final ConcurrentHashMap<Key, Value> data = new ConcurrentHashMap<>();

    // one lock for the whole keyspace: every command runs alone, like redis's single thread.
    // without it 50 clients LPUSHing one key lost 2-4% of the pushes.
    // ReentrantLock not synchronized - synchronized pins virtual threads on java 21
    private final ReentrantLock lock = new ReentrantLock();

    public ReentrantLock lock() {
        return lock;
    }

    public void set(Key key, Value value) {
        data.put(key, value);
    }

    public Value get(Key key) {
        return data.get(key);
    }

    // null if missing, throws if the key holds some other type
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
