package com.prabh.redis.command.generic;

import com.prabh.redis.command.TestClient;
import com.prabh.redis.command.hash.HdelCommand;
import com.prabh.redis.command.hash.HsetCommand;
import com.prabh.redis.command.list.LpopCommand;
import com.prabh.redis.command.list.LpushCommand;
import com.prabh.redis.command.list.RpushCommand;
import com.prabh.redis.command.set.SaddCommand;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.command.string.SetexCommand;
import com.prabh.redis.command.zset.ZaddCommand;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.prabh.redis.command.TestClient.*;
import static org.junit.jupiter.api.Assertions.*;

// EXPIRE TTL PERSIST SETEX, plus how the rest of the commands treat TTLs.
// expected replies all checked against real redis 8. the clock only moves when a test moves it
class ExpiryCommandsTest {

    private static final String NOT_INT = "-ERR value is not an integer or out of range\r\n";
    private static final String BAD_EXPIRE = "-ERR invalid expire time in 'expire' command\r\n";
    private static final String BAD_SETEX = "-ERR invalid expire time in 'setex' command\r\n";

    private long now = 1_764_000_000_000L;
    private TestClient client;

    @BeforeEach
    void setUp() {
        client = new TestClient(new Keyspace(() -> now), new ExpireCommand(), new TtlCommand(), new PersistCommand(),
                new SetexCommand(), new SetCommand(), new GetCommand(), new DelCommand(), new ExistsCommand(),
                new TypeCommand(), new LpushCommand(), new RpushCommand(), new LpopCommand(), new HsetCommand(),
                new HdelCommand(), new SaddCommand(), new ZaddCommand());
    }

    @Test
    void namesAndAritiesMatchRedis() {
        assertEquals(-3, new ExpireCommand().arity());
        assertEquals(2, new TtlCommand().arity());
        assertEquals(2, new PersistCommand().arity());
        assertEquals(4, new SetexCommand().arity());
        assertEquals("setex", new SetexCommand().name());
    }

    // ---- ttl ----

    @Test
    void ttlIsMinusOneWithoutATtlAndMinusTwoWithoutAKey() throws Exception {
        client.send("SET", "k", "v");
        assertEquals(integer(-1), client.send("TTL", "k"));
        assertEquals(integer(-2), client.send("TTL", "missing"));
    }

    @Test
    void ttlRoundsToTheNearestSecond() throws Exception {
        client.send("SET", "k", "v");
        client.send("EXPIRE", "k", "10");
        assertEquals(integer(10), client.send("TTL", "k"));
        now += 499;
        assertEquals(integer(10), client.send("TTL", "k"));
        now += 1;
        assertEquals(integer(10), client.send("TTL", "k"));
        now += 1;
        assertEquals(integer(9), client.send("TTL", "k"));
        now += 9_000;
        assertEquals(integer(0), client.send("TTL", "k"));
    }

    // ---- expire ----

    @Test
    void expireOnAMissingKeyIsZero() throws Exception {
        assertEquals(integer(0), client.send("EXPIRE", "missing", "10"));
        assertEquals(integer(0), client.send("EXPIRE", "missing", "-5"));
    }

    @Test
    void theKeyIsGoneOnceItsTimeIsUp() throws Exception {
        client.send("SET", "k", "v");
        assertEquals(integer(1), client.send("EXPIRE", "k", "1"));
        now += 1000;
        assertEquals(bulk("v"), client.send("GET", "k"));
        now += 1;
        assertEquals("$-1\r\n", client.send("GET", "k"));
        assertEquals(integer(-2), client.send("TTL", "k"));
        assertEquals(integer(0), client.send("EXISTS", "k"));
        assertEquals("+none\r\n", client.send("TYPE", "k"));
    }

    @Test
    void zeroOrNegativeSecondsDeleteTheKeyAndSayOne() throws Exception {
        client.send("SET", "a", "v");
        client.send("SET", "b", "v");
        assertEquals(integer(1), client.send("EXPIRE", "a", "0"));
        assertEquals(integer(1), client.send("EXPIRE", "b", "-5"));
        assertEquals(integer(0), client.send("EXISTS", "a", "b"));
    }

    @Test
    void expireReplacesAnEarlierTtl() throws Exception {
        client.send("SET", "k", "v");
        client.send("EXPIRE", "k", "100");
        client.send("EXPIRE", "k", "5");
        assertEquals(integer(5), client.send("TTL", "k"));
    }

    @ParameterizedTest(name = "EXPIRE k {0} -> {1}")
    @CsvSource(delimiter = '|', value = {
            "x|not int", "1.5|not int", "01|not int", "+1|not int", "''|not int", "99999999999999999999|not int",
            "9223372036854775807|invalid", "9223372036854775|invalid", "9223372036854774|invalid",
            "-9223372036854775808|invalid", "-9223372036854776|invalid",
            "922337203685477|ok", "-9223372036854775|ok (deleted)",
    })
    void expireSecondsAreCheckedLikeRedis(String seconds, String outcome) throws Exception {
        client.send("SET", "k", "v");
        String reply = client.send("EXPIRE", "k", seconds);
        switch (outcome) {
            case "not int" -> assertEquals(NOT_INT, reply);
            case "invalid" -> assertEquals(BAD_EXPIRE, reply);
            default -> assertEquals(integer(1), reply);
        }
        if (!outcome.equals("ok (deleted)") && !outcome.equals("ok")) {
            // a rejected EXPIRE leaves the key exactly as it was
            assertEquals(integer(-1), client.send("TTL", "k"));
        }
    }

    @Test
    void expireOptionsAreCheckedBeforeTheSeconds() throws Exception {
        client.send("SET", "k", "v");
        assertEquals("-ERR Unsupported option BOGUS\r\n", client.send("EXPIRE", "k", "x", "BOGUS"));
        assertEquals("-ERR Unsupported option bogus\r\n", client.send("EXPIRE", "missing", "10", "bogus"));
        // real redis options we haven't built
        for (String option : new String[]{"NX", "xx", "GT", "lt"}) {
            assertEquals("-ERR syntax error\r\n", client.send("EXPIRE", "k", "10", option), option);
        }
        assertEquals(integer(-1), client.send("TTL", "k"));
    }

    @Test
    void unsupportedOptionTextIsSanitisedLikeRedis() throws Exception {
        assertEquals("-ERR Unsupported option a b\r\n", client.send("EXPIRE", "k", "1", "a\r\nb".replace("\r\n", "\n")));
    }

    // ---- persist ----

    @Test
    void persistRemovesTheTtlOnce() throws Exception {
        client.send("SET", "k", "v");
        client.send("EXPIRE", "k", "100");
        assertEquals(integer(1), client.send("PERSIST", "k"));
        assertEquals(integer(0), client.send("PERSIST", "k"));
        assertEquals(integer(0), client.send("PERSIST", "missing"));
        assertEquals(integer(-1), client.send("TTL", "k"));
        now += 1_000_000;
        assertEquals(bulk("v"), client.send("GET", "k"));
    }

    // ---- setex ----

    @Test
    void setexStoresWithATtl() throws Exception {
        assertEquals("+OK\r\n", client.send("SETEX", "s", "100", "val"));
        assertEquals(integer(100), client.send("TTL", "s"));
        assertEquals(bulk("val"), client.send("GET", "s"));
    }

    @Test
    void setexRejectsBadSeconds() throws Exception {
        assertEquals(BAD_SETEX, client.send("SETEX", "s", "0", "v"));
        assertEquals(BAD_SETEX, client.send("SETEX", "s", "-1", "v"));
        assertEquals(BAD_SETEX, client.send("SETEX", "s", "9223372036854775807", "v"));
        assertEquals(BAD_SETEX, client.send("SETEX", "s", "-9223372036854775808", "v"));
        assertEquals(NOT_INT, client.send("SETEX", "s", "x", "v"));
        assertEquals(integer(0), client.send("EXISTS", "s"));
    }

    // redis 8 doesn't overflow-check the add: the deadline wraps negative and the key is just gone
    @Test
    void setexWithAWrappingDeadlineSaysOkAndLeavesNoKey() throws Exception {
        client.send("SET", "s", "old");
        assertEquals("+OK\r\n", client.send("SETEX", "s", "9223372036854774", "v"));
        assertEquals(integer(0), client.send("EXISTS", "s"));
    }

    @Test
    void setexReplacesAnyType() throws Exception {
        client.send("LPUSH", "l", "a");
        assertEquals("+OK\r\n", client.send("SETEX", "l", "10", "v"));
        assertEquals("+string\r\n", client.send("TYPE", "l"));
        assertEquals(integer(10), client.send("TTL", "l"));
    }

    // ---- how other commands treat a ttl ----

    @Test
    void setClearsTheTtl() throws Exception {
        client.send("SET", "k", "v");
        client.send("EXPIRE", "k", "100");
        client.send("SET", "k", "v2");
        assertEquals(integer(-1), client.send("TTL", "k"));
    }

    // the old deadline used to delete the value SET had just written
    @Test
    void setOnAnExpiredKeyStoresTheNewValue() throws Exception {
        client.send("SET", "k", "old");
        client.send("EXPIRE", "k", "1");
        now += 1001;
        assertEquals("+OK\r\n", client.send("SET", "k", "new"));
        assertEquals(bulk("new"), client.send("GET", "k"));
        assertEquals(integer(-1), client.send("TTL", "k"));
    }

    @Test
    void addingToACollectionKeepsItsTtl() throws Exception {
        client.send("RPUSH", "l", "a");
        client.send("HSET", "h", "f", "v");
        client.send("SADD", "s", "a");
        client.send("ZADD", "z", "1", "a");
        for (String key : new String[]{"l", "h", "s", "z"}) {
            client.send("EXPIRE", key, "100");
        }
        client.send("RPUSH", "l", "b");
        client.send("HSET", "h", "g", "v");
        client.send("SADD", "s", "b");
        client.send("ZADD", "z", "2", "b");
        for (String key : new String[]{"l", "h", "s", "z"}) {
            assertEquals(integer(100), client.send("TTL", key), key);
        }
    }

    @Test
    void anEmptiedCollectionTakesItsTtlWithIt() throws Exception {
        client.send("RPUSH", "q", "a");
        client.send("EXPIRE", "q", "100");
        client.send("LPOP", "q");
        assertEquals(integer(-2), client.send("TTL", "q"));
        client.send("RPUSH", "q", "b");
        assertEquals(integer(-1), client.send("TTL", "q"));

        client.send("HSET", "h", "f", "v");
        client.send("EXPIRE", "h", "100");
        client.send("HDEL", "h", "f");
        client.send("HSET", "h", "f", "v");
        assertEquals(integer(-1), client.send("TTL", "h"));
    }

    @Test
    void delTakesTheTtlWithIt() throws Exception {
        client.send("RPUSH", "r", "a");
        client.send("EXPIRE", "r", "100");
        client.send("DEL", "r");
        client.send("RPUSH", "r", "c");
        assertEquals(integer(-1), client.send("TTL", "r"));
    }

    @Test
    void anExpiredKeyActsMissingForEveryCommand() throws Exception {
        for (String key : new String[]{"a", "b", "c", "d"}) {
            client.send("SET", key, "v");
            client.send("EXPIRE", key, "1");
        }
        now += 1001;
        assertEquals(integer(0), client.send("DEL", "a"));
        assertEquals(integer(0), client.send("EXPIRE", "b", "100"));
        assertEquals(integer(0), client.send("PERSIST", "c"));
        // a list command on an expired string doesn't get WRONGTYPE - the string is gone
        assertEquals(integer(1), client.send("LPUSH", "d", "x"));
        assertEquals("+list\r\n", client.send("TYPE", "d"));
        assertEquals(integer(-1), client.send("TTL", "d"));
    }

    @Test
    void arityErrors() throws Exception {
        assertEquals("-ERR wrong number of arguments for 'ttl' command\r\n", client.send("TTL"));
        assertEquals("-ERR wrong number of arguments for 'ttl' command\r\n", client.send("TTL", "a", "b"));
        assertEquals("-ERR wrong number of arguments for 'persist' command\r\n", client.send("PERSIST"));
        assertEquals("-ERR wrong number of arguments for 'expire' command\r\n", client.send("EXPIRE", "k"));
        assertEquals("-ERR wrong number of arguments for 'setex' command\r\n", client.send("SETEX", "k", "10"));
        assertEquals("-ERR wrong number of arguments for 'setex' command\r\n", client.send("SETEX", "k", "10", "v", "x"));
    }
}
