package com.prabh.redis.replication;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class BacklogTest {

    @Test
    void handsBackWhatWasMissedWhileItsStillThere() {
        Backlog b = new Backlog(16);
        b.append("hello ".getBytes());
        b.append("world".getBytes());
        assertEquals("world", new String(b.from(6)));
        assertEquals("hello world", new String(b.from(0)));
        assertEquals("", new String(b.from(11)));
        assertNull(b.from(12), "an offset from the future");
    }

    @Test
    void oldBytesFallOffTheEnd() {
        Backlog b = new Backlog(8);
        b.append("abcdefghij".getBytes());   // more than fits at once
        assertEquals(2, b.start());
        assertNull(b.from(1));
        assertEquals("cdefghij", new String(b.from(2)));
        b.append("XY".getBytes());
        assertEquals("efghijXY", new String(b.from(4)));
    }

    // compared with simply keeping the whole stream
    @Test
    void randomAppendsAgreeWithTheFullStream() {
        Random random = new Random(4);
        Backlog b = new Backlog(1000);
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < 2000; i++) {
            byte[] chunk = new byte[random.nextInt(300)];
            for (int j = 0; j < chunk.length; j++) {
                chunk[j] = (byte) ('a' + random.nextInt(26));
            }
            b.append(chunk);
            all.append(new String(chunk));
            long from = Math.max(b.start(), all.length() - random.nextInt(1000));
            assertEquals(all.substring((int) from), new String(b.from(from)));
        }
    }
}
