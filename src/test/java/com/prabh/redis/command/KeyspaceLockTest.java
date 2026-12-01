package com.prabh.redis.command;

import com.prabh.redis.command.list.LlenCommand;
import com.prabh.redis.command.list.LpushCommand;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class KeyspaceLockTest {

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
                    throw new RuntimeException(e);
                }
            }));
        }
        for (Thread t : threads) {
            t.join();
        }

        assertEquals(":" + clients * pushesEach + "\r\n", new TestClient(keyspace, new LlenCommand()).send("LLEN", "k"));
    }
}
