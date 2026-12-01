package com.prabh.redis.command.generic;

import com.prabh.redis.command.TestClient;
import com.prabh.redis.command.list.LpushCommand;
import com.prabh.redis.command.string.SetCommand;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

// error cases checked byte for byte against real redis. full iterations are compared as sets,
// because cursor values and order are each server's own business
class ScanCommandTest {

    private static final String SYNTAX = "-ERR syntax error\r\n";
    private TestClient client;

    @BeforeEach
    void setUp() throws Exception {
        client = new TestClient(new ScanCommand(), new KeysCommand(), new SetCommand(), new LpushCommand());
        for (String k : new String[]{"a", "ab", "abc", "b", "hello", "hallo", ""}) {
            client.send("SET", k, "1");
        }
        client.send("LPUSH", "lst", "x");
    }

    private static List<String> bulks(String reply) {
        List<String> out = new ArrayList<>();
        String[] lines = reply.split("\r\n", -1);
        for (int i = 0; i < lines.length - 1; i++) {
            if (lines[i].startsWith("$") && !lines[i].equals("$-1")) {
                out.add(lines[++i]);
            }
        }
        return out;
    }

    private List<String> fullScan(String... options) throws Exception {
        List<String> found = new ArrayList<>();
        String cursor = "0";
        do {
            String[] args = new String[2 + options.length];
            args[0] = "SCAN";
            args[1] = cursor;
            System.arraycopy(options, 0, args, 2, options.length);
            List<String> reply = bulks(client.send(args));
            cursor = reply.get(0);
            found.addAll(reply.subList(1, reply.size()));
        } while (!cursor.equals("0"));
        return found.stream().distinct().sorted().toList();
    }

    @Test
    void namesAndArities() {
        assertEquals(-2, new ScanCommand().arity());
        assertEquals(2, new KeysCommand().arity());
        assertEquals("keys", new KeysCommand().name());
    }

    @Test
    void fullScansFindTheRightKeys() throws Exception {
        assertEquals(List.of("", "a", "ab", "abc", "b", "hallo", "hello", "lst"), fullScan());
        assertEquals(List.of("", "a", "ab", "abc", "b", "hallo", "hello", "lst"), fullScan("MATCH", "*", "COUNT", "2"));
        assertEquals(List.of("a", "ab", "abc"), fullScan("MATCH", "a*", "COUNT", "1"));
        assertEquals(List.of("lst"), fullScan("TYPE", "LIST"));
        assertEquals(List.of(), fullScan("TYPE", "bogus"));
    }

    @Test
    void aBigCountFinishesInOneCall() throws Exception {
        assertTrue(client.send("SCAN", "0", "COUNT", "1000").startsWith("*2\r\n$1\r\n0\r\n*8\r\n"));
    }

    @Test
    void argumentErrorsMatchRedis() throws Exception {
        assertEquals("-ERR invalid cursor\r\n", client.send("SCAN", "x"));
        assertEquals("-ERR invalid cursor\r\n", client.send("SCAN", "-1"));
        assertEquals("-ERR invalid cursor\r\n", client.send("SCAN", "18446744073709551616"));
        assertEquals("-ERR invalid cursor\r\n", client.send("SCAN", "x", "FOO"));
        assertEquals(SYNTAX, client.send("SCAN", "0", "COUNT", "0"));
        assertEquals(SYNTAX, client.send("SCAN", "0", "COUNT", "-1"));
        assertEquals("-ERR value is not an integer or out of range\r\n", client.send("SCAN", "0", "COUNT", "x"));
        assertEquals(SYNTAX, client.send("SCAN", "0", "COUNT"));
        assertEquals(SYNTAX, client.send("SCAN", "0", "MATCH"));
        assertEquals(SYNTAX, client.send("SCAN", "0", "FOO", "1"));
        assertEquals("-ERR NOVALUES option can only be used in HSCAN\r\n", client.send("SCAN", "0", "NOVALUES"));
    }

    @Test
    void keysReturnsEveryMatchIncludingTheEmptyKeyForAStar() throws Exception {
        assertEquals(List.of("", "a", "ab", "abc", "b", "hallo", "hello", "lst"),
                bulks(client.send("KEYS", "*")).stream().sorted().toList());
        assertEquals(List.of("hallo", "hello"), bulks(client.send("KEYS", "h?llo")).stream().sorted().toList());
        assertEquals("*0\r\n", client.send("KEYS", "zzz*"));
    }
}
