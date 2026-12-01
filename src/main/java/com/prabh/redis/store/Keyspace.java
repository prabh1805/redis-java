package com.prabh.redis.store;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import java.util.function.BiConsumer;
import java.util.random.RandomGenerator;

public class Keyspace {
    private KeyTable data = new KeyTable();

    // only keys with a TTL
    private ExpiryTable expires = new ExpiryTable();

    private final LongSupplier clock;

    // one lock for everything, like redis's single thread. ReentrantLock since synchronized pins virtual threads
    private final ReentrantLock lock = new ReentrantLock();

    private final AtomicLong expiredKeys = new AtomicLong();

    public Keyspace() {
        this(System::currentTimeMillis);
    }

    public Keyspace(LongSupplier clock) {
        this.clock = clock;
    }

    public ReentrantLock lock() {
        return lock;
    }

    public long now() {
        return clock.getAsLong();
    }

    // keeps the TTL. expire a stale key first or its old deadline kills the new value
    public void set(Key key, Value value) {
        expireIfDue(key);
        data.put(key, value);
    }

    public Value get(Key key) {
        expireIfDue(key);
        return data.get(key);
    }

    public Value get(Key key, Type expected) {
        Value value = get(key);
        if (value != null && value.type() != expected) {
            throw new WrongTypeException();
        }
        return value;
    }

    public boolean delete(Key key) {
        expireIfDue(key);
        expires.remove(key);
        return data.remove(key) != null;
    }

    public boolean exists(Key key) {
        expireIfDue(key);
        return data.containsKey(key);
    }

    public void setExpiry(Key key, long deadline) {
        expires.put(key, deadline);
    }

    public Long expiry(Key key) {
        expireIfDue(key);
        return expires.get(key);
    }

    public boolean persist(Key key) {
        expireIfDue(key);
        return expires.remove(key);
    }

    public void clear() {
        data = new KeyTable();
        expires = new ExpiryTable();
    }

    // counts expired keys nobody cleaned up yet, same as redis
    public int size() {
        return data.size();
    }

    public long expiredKeys() {
        return expiredKeys.get();
    }

    public int keysWithTtl() {
        return expires.size();
    }

    public int expireRandomKeys(int count, RandomGenerator random) {
        long now = clock.getAsLong();
        int expired = 0;
        for (int i = 0; i < count && expires.size() > 0; i++) {
            int slot = random.nextInt(expires.size());
            if (now > expires.deadlineAt(slot)) {
                Key key = expires.keyAt(slot);
                expires.remove(key);
                data.remove(key);
                expiredKeys.incrementAndGet();
                expired++;
            }
        }
        return expired;
    }

    // walks top down: swap-remove moves the last slot (already seen) into the hole,
    // so a key can repeat but never gets skipped
    public long scan(long cursor, int count, BiConsumer<Key, Value> visitor) {
        int slot = (int) Math.min(cursor == 0 ? Long.MAX_VALUE : cursor, data.size()) - 1;
        int visited = 0;
        while (slot >= 0 && visited < count) {
            Key key = data.keyAt(slot);
            expireIfDue(key);
            if (data.keyAt(slot) == key) {
                visitor.accept(key, data.valueAt(slot));
            }
            slot--;
            visited++;
        }
        return slot < 0 ? 0 : slot + 1;
    }

    private void expireIfDue(Key key) {
        Long deadline = expires.get(key);
        if (deadline != null && clock.getAsLong() > deadline) {
            expires.remove(key);
            data.remove(key);
            expiredKeys.incrementAndGet();
        }
    }
}
