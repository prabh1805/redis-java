package com.prabh.redis.protocol;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

// the parser's own tests (RespParserTest) all run through this decoder now; these cover what only
// the push-style interface can show
class RespDecoderTest {

    private static List<List<String>> decodeAll(RespDecoder decoder) throws ProtocolException {
        List<List<String>> out = new ArrayList<>();
        List<byte[]> cmd;
        while ((cmd = decoder.next()) != null) {
            out.add(cmd.stream().map(b -> new String(b, StandardCharsets.ISO_8859_1)).toList());
        }
        return out;
    }

    private static final byte[] PIPELINE = ("*3\r\n$3\r\nSET\r\n$1\r\nk\r\n$5\r\nhello\r\n"
            + "PING\r\n\r\n*0\r\n*2\r\n$4\r\nECHO\r\n$0\r\n\r\n"
            + "SET k \"a b\"\n").getBytes(StandardCharsets.ISO_8859_1);

    private static final List<List<String>> EXPECTED = List.of(
            List.of("SET", "k", "hello"), List.of("PING"), List.of(), List.of(), List.of("ECHO", ""), List.of("SET", "k", "a b"));

    @Test
    void aPipelineFedAtOnceDecodesInOrder() throws Exception {
        RespDecoder decoder = new RespDecoder();
        decoder.feed(PIPELINE, 0, PIPELINE.length);
        assertEquals(EXPECTED, decodeAll(decoder));
        assertTrue(decoder.idle());
    }

    // the whole point: bytes arrive in any size of piece, the result mustn't care
    @Test
    void anySplitOfTheInputGivesTheSameCommands() throws Exception {
        Random random = new Random(9);
        for (int trial = 0; trial < 500; trial++) {
            RespDecoder decoder = new RespDecoder();
            List<List<String>> got = new ArrayList<>();
            int at = 0;
            while (at < PIPELINE.length) {
                int n = trial == 0 ? 1 : 1 + random.nextInt(12);
                n = Math.min(n, PIPELINE.length - at);
                decoder.feed(PIPELINE, at, n);
                at += n;
                got.addAll(decodeAll(decoder));
            }
            assertEquals(EXPECTED, got, "trial " + trial);
        }
    }

    @Test
    void halfARequestIsNotIdleAndGivesNothingYet() throws Exception {
        RespDecoder decoder = new RespDecoder();
        byte[] half = "*2\r\n$4\r\nECHO\r\n$3\r\nab".getBytes();
        decoder.feed(half, 0, half.length);
        assertNull(decoder.next());
        assertFalse(decoder.idle());
        decoder.feed("c\r\n".getBytes(), 0, 3);
        assertEquals(List.of(List.of("ECHO", "abc")), decodeAll(decoder));
        assertTrue(decoder.idle());
    }

    // RJ-29: a header announcing 16MB used to make the server allocate 16MB on the spot
    @Test
    void aBulkHeaderAloneDoesNotReserveItsFullLength() throws Exception {
        RespDecoder decoder = new RespDecoder();
        byte[] header = "*1\r\n$16777216\r\n".getBytes();
        decoder.feed(header, 0, header.length);
        assertNull(decoder.next());
        assertTrue(decoder.bulkCapacity() <= 1024, "holding " + decoder.bulkCapacity());

        byte[] some = new byte[100_000];
        decoder.feed(some, 0, some.length);
        assertNull(decoder.next());
        assertTrue(decoder.bulkCapacity() < 300_000, "holding " + decoder.bulkCapacity());
    }

    @Test
    void aFullSizedBulkStillArrivesWhole() throws Exception {
        RespDecoder decoder = new RespDecoder();
        int size = 3_000_000;
        byte[] header = ("*1\r\n$" + size + "\r\n").getBytes();
        decoder.feed(header, 0, header.length);
        byte[] chunk = new byte[65536];
        for (int sent = 0; sent < size; sent += chunk.length) {
            java.util.Arrays.fill(chunk, (byte) (sent / chunk.length));
            decoder.feed(chunk, 0, Math.min(chunk.length, size - sent));
            assertNull(decoder.next());
        }
        decoder.feed("\r\n".getBytes(), 0, 2);
        List<byte[]> cmd = decoder.next();
        assertEquals(size, cmd.get(0).length);
        assertEquals((byte) 45, cmd.get(0)[45 * 65536]);
    }

    @Test
    void completedBytesStopsAtTheLastWholeRequest() throws Exception {
        RespDecoder decoder = new RespDecoder();
        byte[] input = "*1\r\n$4\r\nPING\r\n*1\r\n$4\r\nPI".getBytes();
        decoder.feed(input, 0, input.length);
        decodeAll(decoder);
        assertEquals(14, decoder.completedBytes());
    }
}
