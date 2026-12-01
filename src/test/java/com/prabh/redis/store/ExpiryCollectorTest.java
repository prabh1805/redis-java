package com.prabh.redis.store;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ExpiryCollectorTest {

    // the collector runs on its own thread every 100ms, so this one has to wait for real.
    // the keyspace clock is fixed though, so what counts as expired doesn't move
    @Test
    void clearsExpiredKeysNobodyReadsInTheBackground() throws Exception {
        long now = 1_764_000_000_000L;
        Keyspace keyspace = new Keyspace(() -> now);
        for (int i = 0; i < 1000; i++) {
            Key key = new Key(("k" + i).getBytes());
            keyspace.set(key, new StringValue("v".getBytes()));
            keyspace.setExpiry(key, i < 600 ? now - 1 : now + 60_000);
        }

        ExpiryCollector collector = new ExpiryCollector(keyspace);
        collector.start();
        try {
            long giveUp = System.nanoTime() + 2_000_000_000L;
            while (keyspace.size() > 400 && System.nanoTime() < giveUp) {
                Thread.sleep(20);
            }
        } finally {
            collector.stop();
        }

        assertEquals(400, keyspace.size());
    }
}
