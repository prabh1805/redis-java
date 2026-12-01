package com.prabh.redis.command.zset;

import com.prabh.redis.command.TestClient;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.store.Key;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.prabh.redis.command.TestClient.*;
import static org.junit.jupiter.api.Assertions.*;

// expected replies checked against real redis
class ZsetCommandsTest {

    private static final String SYNTAX = "-ERR syntax error\r\n";
    private TestClient client;

    @BeforeEach
    void setUp() throws Exception {
        client = new TestClient(new ZaddCommand(), new ZscoreCommand(), new ZrangeCommand(), new ZrangebyscoreCommand(),
                new ZremCommand(), new SetCommand(), new GetCommand());
        client.send("ZADD", "z", "1", "a", "2", "b", "2", "c", "3", "d", "-1", "e");
    }

    @Test
    void namesAndAritiesMatchRedis() {
        assertEquals("zadd", new ZaddCommand().name());
        assertEquals(-4, new ZaddCommand().arity());
        assertEquals(3, new ZscoreCommand().arity());
        assertEquals(-4, new ZrangeCommand().arity());
        assertEquals("zrangebyscore", new ZrangebyscoreCommand().name());
        assertEquals(-4, new ZrangebyscoreCommand().arity());
        assertEquals(-3, new ZremCommand().arity());
    }

    // ---- zadd / zscore ----

    @Test
    void zaddCountsNewMembersOnly() throws Exception {
        assertEquals(integer(0), client.send("ZADD", "z", "9", "a"));
        assertEquals(integer(1), client.send("ZADD", "z", "1", "n", "2", "n"));
        assertEquals(bulk("9"), client.send("ZSCORE", "z", "a"));
        assertEquals(bulk("2"), client.send("ZSCORE", "z", "n"));
    }

    @Test
    void zaddWithABadScoreAddsNothing() throws Exception {
        assertEquals("-ERR value is not a valid float\r\n", client.send("ZADD", "z", "5", "q", "x", "r"));
        assertEquals("$-1\r\n", client.send("ZSCORE", "z", "q"));
    }

    @Test
    void zaddWithAnOddPairIsASyntaxError() throws Exception {
        assertEquals(SYNTAX, client.send("ZADD", "z", "1", "a", "2"));
        assertEquals("-ERR wrong number of arguments for 'zadd' command\r\n", client.send("ZADD", "z", "1"));
    }

    @Test
    void zaddFlagsAreRejectedNotMisreadAsScores() throws Exception {
        for (String flag : new String[]{"NX", "xx", "GT", "lt", "CH", "incr"}) {
            assertEquals(SYNTAX, client.send("ZADD", "z", flag, "1", "a"), flag);
        }
    }

    @Test
    void zscoreFormatsLikeRedis() throws Exception {
        client.send("ZADD", "p", "1e20", "big", "0.1", "tenth", "-inf", "low", "-0", "nz", "1e17", "int");
        assertEquals(bulk("1e+20"), client.send("ZSCORE", "p", "big"));
        assertEquals(bulk("0.1"), client.send("ZSCORE", "p", "tenth"));
        assertEquals(bulk("-inf"), client.send("ZSCORE", "p", "low"));
        assertEquals(bulk("0"), client.send("ZSCORE", "p", "nz"));
        assertEquals(bulk("100000000000000000"), client.send("ZSCORE", "p", "int"));
        assertEquals("$-1\r\n", client.send("ZSCORE", "p", "nope"));
        assertEquals("$-1\r\n", client.send("ZSCORE", "missing", "a"));
    }

    // ---- zrange ----

    @Test
    void zrangeByIndex() throws Exception {
        assertEquals(array("e", "a", "b", "c", "d"), client.send("ZRANGE", "z", "0", "-1"));
        assertEquals(array("c", "d"), client.send("ZRANGE", "z", "-2", "-1"));
        assertEquals("*0\r\n", client.send("ZRANGE", "z", "3", "1"));
        assertEquals(array("e", "-1", "a", "1"), client.send("ZRANGE", "z", "0", "1", "withscores"));
        assertEquals(array("e", "-1", "a", "1"), client.send("ZRANGE", "z", "0", "1", "WITHSCORES", "WITHSCORES"));
        assertEquals("*0\r\n", client.send("ZRANGE", "missing", "0", "-1"));
    }

    @Test
    void zrangeErrorsComeInRedisOrder() throws Exception {
        assertEquals("-ERR value is not an integer or out of range\r\n", client.send("ZRANGE", "z", "a", "1"));
        assertEquals(SYNTAX, client.send("ZRANGE", "z", "a", "b", "FOO"));
        // real redis options we don't support
        assertEquals(SYNTAX, client.send("ZRANGE", "z", "0", "1", "BYSCORE"));
        assertEquals(SYNTAX, client.send("ZRANGE", "z", "0", "1", "REV"));
        assertEquals(SYNTAX, client.send("ZRANGE", "z", "0", "1", "LIMIT", "0", "1"));
    }

    // ---- zrangebyscore ----

    @ParameterizedTest(name = "ZRANGEBYSCORE z \"{0}\" \"{1}\"")
    @CsvSource(delimiter = '|', value = {
            "2|2|bc", "(2|3|d", "(1|(3|bc", "-inf|+inf|eabcd", "(-inf|(+inf|eabcd", "3|1|''",
            " 2|2|bc", "''|1|a", "(|5|abcd", "1e400|inf|''", "-1e400|0|e", "inf|-inf|''", "0x1|2|abc",
            "-INF|+Infinity|eabcd", "(2|(2|''", "2|(2|''",
    })
    void zrangebyscoreBounds(String min, String max, String expected) throws Exception {
        String[] items = expected.chars().mapToObj(c -> String.valueOf((char) c)).toArray(String[]::new);
        assertEquals(array(items), client.send("ZRANGEBYSCORE", "z", min, max));
    }

    @Test
    void zrangebyscoreOptions() throws Exception {
        assertEquals(array("a", "b"), client.send("ZRANGEBYSCORE", "z", "-inf", "+inf", "LIMIT", "1", "2"));
        assertEquals(array("a", "1", "b", "2"), client.send("ZRANGEBYSCORE", "z", "-inf", "+inf", "LIMIT", "1", "2", "WITHSCORES"));
        assertEquals(array("a", "1"), client.send("ZRANGEBYSCORE", "z", "-inf", "+inf", "WITHSCORES", "LIMIT", "1", "1"));
        assertEquals(array("e", "a", "b", "c", "d"), client.send("ZRANGEBYSCORE", "z", "-inf", "+inf", "LIMIT", "0", "-1"));
        assertEquals("*0\r\n", client.send("ZRANGEBYSCORE", "z", "-inf", "+inf", "LIMIT", "-1", "2"));
        assertEquals("*0\r\n", client.send("ZRANGEBYSCORE", "z", "-inf", "+inf", "LIMIT", "0", "0"));
        assertEquals(array("a"), client.send("ZRANGEBYSCORE", "z", "-inf", "+inf", "LIMIT", "0", "1", "LIMIT", "1", "1"));
        assertEquals("*0\r\n", client.send("ZRANGEBYSCORE", "missing", "0", "1"));
    }

    @Test
    void zrangebyscoreErrorsComeInRedisOrder() throws Exception {
        assertEquals(SYNTAX, client.send("ZRANGEBYSCORE", "z", "-inf", "+inf", "LIMIT", "1"));
        assertEquals(SYNTAX, client.send("ZRANGEBYSCORE", "z", "-inf", "+inf", "FOO"));
        assertEquals(SYNTAX, client.send("ZRANGEBYSCORE", "z", "x", "1", "FOO"));
        assertEquals("-ERR value is not an integer or out of range\r\n", client.send("ZRANGEBYSCORE", "z", "x", "1", "LIMIT", "x", "1"));
        String notFloat = "-ERR min or max is not a float\r\n";
        assertEquals(notFloat, client.send("ZRANGEBYSCORE", "z", "x", "1"));
        assertEquals(notFloat, client.send("ZRANGEBYSCORE", "z", "((2", "3"));
        assertEquals(notFloat, client.send("ZRANGEBYSCORE", "z", "nan", "1"));
        assertEquals(notFloat, client.send("ZRANGEBYSCORE", "missing", "x", "1"));
    }

    // ---- ties ----

    @Test
    void equalScoresAreOrderedByMemberBytes() throws Exception {
        client.sendBytes("ZADD".getBytes(), "t".getBytes(), "1".getBytes(), "b".getBytes(), "1".getBytes(), "a".getBytes(),
                "1".getBytes(), "B".getBytes(), "1".getBytes(), new byte[]{(byte) 0xFF}, "1".getBytes(), new byte[0],
                "1".getBytes(), "ab".getBytes());
        byte[] reply = client.sendBytes("ZRANGE".getBytes(), "t".getBytes(), "0".getBytes(), "-1".getBytes());
        byte[] expected = "*6\r\n$0\r\n\r\n$1\r\nB\r\n$1\r\na\r\n$2\r\nab\r\n$1\r\nb\r\n$1\r\nÿ\r\n"
                .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        assertArrayEquals(expected, reply);
    }

    // ---- zrem and cleanup ----

    @Test
    void zremCountsAndTheLastOneDeletesTheKey() throws Exception {
        assertEquals(integer(1), client.send("ZREM", "z", "a", "a", "nope"));
        assertEquals(integer(0), client.send("ZREM", "missing", "a"));
        assertEquals("$-1\r\n", client.send("ZSCORE", "z", "a"));
        assertEquals(array("b", "c"), client.send("ZRANGEBYSCORE", "z", "2", "2"));
        assertEquals(integer(4), client.send("ZREM", "z", "e", "b", "c", "d"));
        assertFalse(client.keyspace.exists(new Key("z".getBytes())));
    }

    // ---- wrong type ----

    @Test
    void everyZsetCommandOnAStringKeyIsWrongTypeOnceItsArgumentsParse() throws Exception {
        client.send("SET", "s", "x");
        assertEquals(WRONGTYPE, client.send("ZADD", "s", "1", "a"));
        assertEquals(WRONGTYPE, client.send("ZSCORE", "s", "a"));
        assertEquals(WRONGTYPE, client.send("ZRANGE", "s", "0", "1"));
        assertEquals(WRONGTYPE, client.send("ZRANGEBYSCORE", "s", "0", "1"));
        assertEquals(WRONGTYPE, client.send("ZREM", "s", "a"));
        assertEquals("-ERR value is not a valid float\r\n", client.send("ZADD", "s", "x", "a"));
        assertEquals(SYNTAX, client.send("ZADD", "s", "1", "a", "2"));
        assertEquals("-ERR value is not an integer or out of range\r\n", client.send("ZRANGE", "s", "a", "b"));
        assertEquals("-ERR min or max is not a float\r\n", client.send("ZRANGEBYSCORE", "s", "x", "1"));
        assertEquals(bulk("x"), client.send("GET", "s"));
    }

    @Test
    void getOnAZsetIsWrongType() throws Exception {
        assertEquals(WRONGTYPE, client.send("GET", "z"));
    }
}
