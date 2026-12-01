package com.prabh.redis.net;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class ByteReaderTest {

    private static final int TRAY_SIZE = 8192;

    private static ByteReader readerFor(byte... input) {
        return new ByteReader(new ByteArrayInputStream(input));
    }

    @Test
    void returnsBytesInOrderAcrossATrayRefill() throws Exception {
        byte[] input = new byte[TRAY_SIZE * 2 + 10];
        for (int i = 0; i < input.length; i++) {
            input[i] = (byte) (i % 251);
        }
        ByteReader reader = readerFor(input);

        for (int i = 0; i < input.length; i++) {
            assertEquals(i % 251, reader.read(), "byte at offset " + i);
        }
        assertEquals(-1, reader.read());
    }

    @Test
    void byte0xFFReturns255NotMinusOne() throws Exception {
        ByteReader reader = readerFor((byte) 0xFF);

        assertEquals(255, reader.read());
        assertEquals(-1, reader.read());
    }

    @Test
    void readSomeHandsBackWhatIsBufferedUpToTheArraySize() throws Exception {
        ByteReader reader = readerFor(new byte[]{1, 2, 3, 4, 5});
        byte[] dst = new byte[3];
        assertEquals(3, reader.readSome(dst));
        assertArrayEquals(new byte[]{1, 2, 3}, dst);
        assertEquals(2, reader.readSome(dst));
        assertEquals(4, dst[0]);
        assertEquals(-1, reader.readSome(dst));
        assertEquals(5, reader.consumed());
    }

    @Test
    void readSomeKeeps0xFFAsAByte() throws Exception {
        byte[] dst = new byte[4];
        assertEquals(1, readerFor(new byte[]{(byte) 0xFF}).readSome(dst));
        assertEquals((byte) 0xFF, dst[0]);
    }

    @Test
    void endOfStreamReturnsMinusOne() throws Exception {
        assertEquals(-1, readerFor().read());
    }

    @Test
    void endOfStreamKeepsReturningMinusOne() throws Exception {
        ByteReader reader = readerFor();

        assertEquals(-1, reader.read());
        assertEquals(-1, reader.read());
    }
}
