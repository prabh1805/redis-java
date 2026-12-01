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
}
