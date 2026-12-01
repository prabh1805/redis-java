package com.prabh.redis.store;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class KeyspaceTest {

    private final Keyspace keyspace = new Keyspace();
    private final Key key = new Key("k".getBytes());

    @Test
    void typedGetOnAMissingKeyReturnsNull() {
        assertNull(keyspace.get(key, Type.LIST));
    }

    @Test
    void typedGetReturnsAValueOfTheExpectedType() {
        StringValue value = new StringValue("v".getBytes());
        keyspace.set(key, value);

        assertSame(value, keyspace.get(key, Type.STRING));
    }

    @Test
    void typedGetOnAKeyOfAnotherTypeThrowsWrongType() {
        keyspace.set(key, new StringValue("v".getBytes()));

        WrongTypeException e = assertThrows(WrongTypeException.class, () -> keyspace.get(key, Type.LIST));
        assertEquals("WRONGTYPE Operation against a key holding the wrong kind of value", e.getMessage());
    }

    @Test
    void typedGetDoesNotRemoveOrChangeTheExistingValue() {
        StringValue value = new StringValue("v".getBytes());
        keyspace.set(key, value);

        assertThrows(WrongTypeException.class, () -> keyspace.get(key, Type.HASH));
        assertSame(value, keyspace.get(key));
    }

    // ---- expiry. time only moves when the test says so ----

    private long now = 1_764_000_000_000L;
    private final Keyspace timed = new Keyspace(() -> now);
    private final Key k = new Key("k".getBytes());

    @Test
    void aKeyIsStillThereAtItsDeadlineAndGoneOneMsLater() {
        timed.set(k, new StringValue("v".getBytes()));
        timed.setExpiry(k, now + 1000);

        now += 1000;
        assertTrue(timed.exists(k));
        now += 1;
        assertFalse(timed.exists(k));
        assertNull(timed.get(k));
        assertNull(timed.expiry(k));
    }

    @Test
    void everyAccessorExpiresLazily() {
        for (Runnable access : new Runnable[]{() -> timed.get(k), () -> timed.get(k, Type.STRING),
                () -> timed.exists(k), () -> timed.expiry(k), () -> timed.persist(k)}) {
            timed.set(k, new StringValue("v".getBytes()));
            timed.setExpiry(k, now - 1);
            access.run();
            assertNull(timed.expiry(k));
            assertFalse(timed.exists(k));
        }
    }

    @Test
    void deleteOfAnExpiredKeyReportsNothingDeleted() {
        timed.set(k, new StringValue("v".getBytes()));
        timed.setExpiry(k, now - 1);
        assertFalse(timed.delete(k));
    }

    @Test
    void setKeepsTheTtlOfALiveKey() {
        timed.set(k, new ListValue());
        timed.setExpiry(k, now + 5000);
        timed.set(k, new ListValue());
        assertEquals(now + 5000, timed.expiry(k));
    }

    // found while writing SET: the old deadline used to delete the value that had just been written
    @Test
    void setOnAnExpiredKeyStartsFreshWithNoTtl() {
        timed.set(k, new StringValue("old".getBytes()));
        timed.setExpiry(k, now - 1);

        timed.set(k, new StringValue("new".getBytes()));

        assertNull(timed.expiry(k));
        assertEquals("new", new String(((StringValue) timed.get(k)).bytes()));
    }

    @Test
    void deleteAndPersistDropTheTtl() {
        timed.set(k, new StringValue("v".getBytes()));
        timed.setExpiry(k, now + 5000);
        assertTrue(timed.persist(k));
        assertFalse(timed.persist(k));
        assertNull(timed.expiry(k));

        timed.setExpiry(k, now + 5000);
        timed.delete(k);
        timed.set(k, new StringValue("v".getBytes()));
        assertNull(timed.expiry(k));
    }

    // ---- the naive sweep ----

    @Test
    void sweepRemovesOnlyKeysPastTheirDeadline() {
        Key dead = new Key("dead".getBytes());
        Key edge = new Key("edge".getBytes());
        Key alive = new Key("alive".getBytes());
        Key forever = new Key("forever".getBytes());
        for (Key key : new Key[]{dead, edge, alive, forever}) {
            timed.set(key, new StringValue("v".getBytes()));
        }
        timed.setExpiry(dead, now - 1);
        timed.setExpiry(edge, now);
        timed.setExpiry(alive, now + 1);

        assertEquals(1, timed.sweepExpired());
        assertEquals(3, timed.size());
        assertNull(timed.expiry(dead));
        // at the deadline exactly is still alive, same as the lazy check
        assertEquals(now, timed.expiry(edge));
    }

    @Test
    void sizeCountsExpiredKeysNobodyHasCleanedUpLikeRedisDbsize() {
        timed.set(k, new StringValue("v".getBytes()));
        timed.setExpiry(k, now - 1);
        assertEquals(1, timed.size());
        timed.sweepExpired();
        assertEquals(0, timed.size());
    }
}
