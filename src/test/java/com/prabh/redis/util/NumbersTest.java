package com.prabh.redis.util;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class NumbersTest {

    @ParameterizedTest
    @ValueSource(strings = {"0", "1", "-1", "42", "-9000", "9223372036854775807", "-9223372036854775808"})
    void acceptsWhatRedisAccepts(String s) {
        assertEquals(Long.parseLong(s), Numbers.parseLong(s.getBytes()));
    }

    // every one of these is rejected by real redis
    @ParameterizedTest
    @ValueSource(strings = {"", "-", "-0", "00", "01", "+2", " 1", "1 ", "1e2", "1.0", "x",
            "9223372036854775808", "-9223372036854775809", "99999999999999999999", "١"})
    void rejectsWhatRedisRejects(String s) {
        assertNull(Numbers.parseLong(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    // ---- scores. every expectation below came from real redis 8 ----

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "1|1.0", "1.5|1.5", "+1|1.0", "1e3|1000.0", "1E3|1000.0", ".5|0.5", "5.|5.0", "00012|12.0",
            "0x10|16.0", "0x1p3|8.0", "0X1.8P1|3.0", "0x.8|0.5",
            "inf|Infinity", "+inf|Infinity", "-inf|-Infinity", "INF|Infinity", "Infinity|Infinity", "-infinity|-Infinity",
            "5e-324|4.9E-324", "1e-320|1.0E-320",
    })
    void parseScoreAcceptsWhatRedisAccepts(String in, double expected) {
        assertEquals(expected, Numbers.parseScore(in.getBytes()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " 1", "1 ", "nan", "NaN", "1d", "1f", "1e400", "-1e400", "1e-400", "1_000",
            "1e", "1e+", "0x", "infinit", "-", "+.", ".", "1\u00002"})
    void parseScoreRejectsWhatRedisRejects(String in) {
        assertNull(Numbers.parseScore(in.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
    }

    @Test
    void parseRangeBoundIsLooserLikeRedis() {
        assertEquals(2.0, Numbers.parseRangeBound(" 2".getBytes()));
        assertEquals(0.0, Numbers.parseRangeBound("".getBytes()));
        assertEquals(Double.POSITIVE_INFINITY, Numbers.parseRangeBound("1e400".getBytes()));
        assertEquals(0.0, Numbers.parseRangeBound("1e-400".getBytes()));
        assertEquals(2.0, Numbers.parseRangeBound(new byte[]{'2', 0, 'z', 'z'}));
        assertEquals(1.0, Numbers.parseRangeBound("0x1".getBytes()));
        assertNull(Numbers.parseRangeBound("  ".getBytes()));
        assertNull(Numbers.parseRangeBound("2 ".getBytes()));
        assertNull(Numbers.parseRangeBound("(2".getBytes()));
        assertNull(Numbers.parseRangeBound("nan".getBytes()));
        assertNull(Numbers.parseRangeBound("x".getBytes()));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "1.1|1.1", "0.1|0.1", "3.0000000000000004|3.0000000000000004",
            "1e20|1e+20", "1e21|1e+21", "1e16|10000000000000000", "1e17|100000000000000000",
            "123456789012345678|123456789012345680", "4611686018427387904|4611686018427387904",
            "1e19|1e+19", "1.5e19|1.5e+19", "1.2345678901234e19|12345678901234000000",
            "1e-5|0.00001", "0.000001|0.000001", "1e-7|1e-7", "1.5e-7|1.5e-7", "2.5e-7|2.5e-7", "0.0001|0.0001",
            "0.00012345678901234|1.2345678901234e-4", "1.23456789012345678|1.2345678901234567",
            "1e300|1e+300", "5e-324|5e-324", "100|100", "-12.75|-12.75", "9007199254740993|9007199254740992",
            "123456.789|123456.789", "1.5e-10|1.5e-10", "-1.5e-10|-1.5e-10",
            "1.7976931348623157e308|1.7976931348623157e+308", "Infinity|inf", "-Infinity|-inf", "0|0",
    })
    void formatScoreMatchesRedis(double in, String expected) {
        assertEquals(expected, Numbers.formatScore(in));
    }

    // redis prints with grisu2, which now and then isn't the shortest form. ours is, and both
    // read back as the same double. 15 in 10000 random doubles differ like this
    @Test
    void knownGrisu2DifferenceStillRoundTrips() {
        assertEquals("7e+22", Numbers.formatScore(7e22));
        assertEquals(7e22, Double.parseDouble("70000000000000004000000"));
    }
}
