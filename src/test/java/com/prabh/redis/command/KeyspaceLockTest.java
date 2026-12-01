package com.prabh.redis.command;

import com.prabh.redis.command.list.LlenCommand;
import com.prabh.redis.command.list.LpopCommand;
import com.prabh.redis.command.list.LpushCommand;
import com.prabh.redis.command.list.RpopCommand;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KeyspaceLockTest {

    // an exception on a virtual thread doesn't fail the test by itself, so collect them
    private final ConcurrentLinkedQueue<Exception> errors = new ConcurrentLinkedQueue<>();

    // before the keyspace lock this lost a few percent of pushes - same thing redis-benchmark showed
    @Test
    void concurrentPushesToOneKeyAreNeverLost() throws Exception {
        Keyspace keyspace = new Keyspace();
        int clients = 32;
        int pushesEach = 2_000;

        List<Thread> threads = new ArrayList<>();
        for (int c = 0; c < clients; c++) {
            TestClient client = new TestClient(keyspace, new LpushCommand());
            threads.add(Thread.ofVirtual().start(() -> {
                try {
                    for (int i = 0; i < pushesEach; i++) {
                        client.send("LPUSH", "k", "v");
                    }
                } catch (Exception e) {
                    errors.add(e);
                }
            }));
        }
        for (Thread t : threads) {
            t.join();
        }

        assertTrue(errors.isEmpty(), () -> "client threads failed: " + errors.peek());
        assertEquals(":" + clients * pushesEach + "\r\n", new TestClient(keyspace, new LlenCommand()).send("LLEN", "k"));
    }

    // the nasty case: a pop empties the list and deletes the key while someone else pushes into
    // that same list object. without the lock that push lands in a list nobody can see any more.
    // every pushed element has to end up either popped or still in the list
    @Test
    void popsRacingPushesNeverLoseAnElement() throws Exception {
        Keyspace keyspace = new Keyspace();
        int pushers = 16;
        int poppers = 16;
        int pushesEach = 2_000;
        AtomicInteger popped = new AtomicInteger();

        List<Thread> threads = new ArrayList<>();
        for (int p = 0; p < pushers; p++) {
            TestClient client = new TestClient(keyspace, new LpushCommand());
            threads.add(Thread.ofVirtual().start(() -> {
                try {
                    for (int i = 0; i < pushesEach; i++) {
                        client.send("LPUSH", "k", "v");
                    }
                } catch (Exception e) {
                    errors.add(e);
                }
            }));
        }
        for (int p = 0; p < poppers; p++) {
            TestClient client = new TestClient(keyspace, new LpopCommand(), new RpopCommand());
            int id = p;
            threads.add(Thread.ofVirtual().start(() -> {
                try {
                    for (int i = 0; i < pushesEach; i++) {
                        String reply = client.send(id % 2 == 0 ? "LPOP" : "RPOP", "k");
                        if (!reply.equals("$-1\r\n")) {
                            popped.incrementAndGet();
                        }
                    }
                } catch (Exception e) {
                    errors.add(e);
                }
            }));
        }
        for (Thread t : threads) {
            t.join();
        }

        assertTrue(errors.isEmpty(), () -> "client threads failed: " + errors.peek());
        String llen = new TestClient(keyspace, new LlenCommand()).send("LLEN", "k");
        int left = Integer.parseInt(llen.substring(1, llen.length() - 2));
        assertEquals(pushers * pushesEach, popped.get() + left);
        if (left == 0) {
            assertFalse(keyspace.exists(new Key("k".getBytes())));
        }
    }
}
