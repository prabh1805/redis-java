package com.prabh.redis.store;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import java.util.function.BiConsumer;
import java.util.random.RandomGenerator;

public class Keyspace {
    // a slot table rather than a hash map so SCAN has something stable to walk. guarded by the lock
    private KeyTable data = new KeyTable();

    // only keys with a TTL live here: key -> deadline in unix ms. keys without one cost nothing.
    // guarded by the lock below, like everything else a command touches
    private ExpiryTable expires = new ExpiryTable();

    // swappable so tests can move time instead of sleeping
    private final LongSupplier clock;

    // one lock for the whole keyspace: every command runs alone, like redis's single thread.
    // without it 50 clients LPUSHing one key lost 2-4% of the pushes.
    // ReentrantLock not synchronized - synchronized pins virtual threads on java 21
    private final ReentrantLock lock = new ReentrantLock();

    // keys removed because their time ran out, lazily or by the collector. redis calls it expired_keys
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

    // leaves a live key's TTL alone - LPUSH onto a key with a TTL keeps it. SET clears it itself.
    // an already-expired key goes first, or its old deadline would kill the new value
    public void set(Key key, Value value) {
        expireIfDue(key);
        data.put(key, value);
    }

    public Value get(Key key) {
        expireIfDue(key);
        return data.get(key);
    }

    // null if missing, throws if the key holds some other type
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

    // the key has to exist
    public void setExpiry(Key key, long deadline) {
        expires.put(key, deadline);
    }

    // deadline in unix ms, or null for no TTL (or no key)
    public Long expiry(Key key) {
        expireIfDue(key);
        return expires.get(key);
    }

    // true if there was a TTL to remove
    public boolean persist(Key key) {
        expireIfDue(key);
        return expires.remove(key);
    }

    // everything gone - a replica does this before loading the master's snapshot. caller holds the lock
    public void clear() {
        data = new KeyTable();
        expires = new ExpiryTable();
    }

    // like redis's DBSIZE this counts expired keys nothing has cleaned up yet
    public int size() {
        return data.size();
    }

    public long expiredKeys() {
        return expiredKeys.get();
    }

    public int keysWithTtl() {
        return expires.size();
    }

    // one round of redis's active expiry: look at `count` random keys that have a TTL and delete
    // the ones past their deadline. returns how many went. caller holds the lock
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

    // SCAN's cursor: walks slots from the top down, `count` slots per call, handing each live key to
    // the visitor. returns the cursor for the next call, 0 when done.
    // why top-down: removing a key moves the *last* slot into the hole. the last slot is always one
    // already visited, so it can land in the unvisited part and come back a second time (SCAN allows
    // duplicates) but a key that's there for the whole scan can never be skipped
    public long scan(long cursor, int count, BiConsumer<Key, Value> visitor) {
        int slot = (int) Math.min(cursor == 0 ? Long.MAX_VALUE : cursor, data.size()) - 1;
        int visited = 0;
        while (slot >= 0 && visited < count) {
            Key key = data.keyAt(slot);
            expireIfDue(key);
            // if it just expired, the slot now holds an entry from the top we've already seen
            if (data.keyAt(slot) == key) {
                visitor.accept(key, data.valueAt(slot));
            }
            slot--;
            visited++;
        }
        return slot < 0 ? 0 : slot + 1;
    }

    // lazy expiry: a key past its deadline gets deleted the moment anything looks at it.
    // redis counts a key as expired once now > deadline
    private void expireIfDue(Key key) {
        Long deadline = expires.get(key);
        if (deadline != null && clock.getAsLong() > deadline) {
            expires.remove(key);
            data.remove(key);
            expiredKeys.incrementAndGet();
        }
    }
}
