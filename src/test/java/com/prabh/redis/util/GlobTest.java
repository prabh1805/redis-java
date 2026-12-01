package com.prabh.redis.util;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GlobTest {

    // every row was checked with KEYS on real redis 8
    @ParameterizedTest(name = "\"{0}\" vs \"{1}\" -> {2}")
    @CsvSource(delimiter = '|', value = {
            "a*|abc|true", "a*|b|false", "h?llo|hello|true", "h?llo|hllo|false", "h*llo|hllo|true",
            "h*llo|heeeello|true", "h[ae]llo|hallo|true", "h[ae]llo|hxllo|false", "h[^e]llo|hello|false",
            "h[^e]llo|hxllo|true", "h[a-b]llo|hallo|true", "h[a-b]llo|hello|false",
            "h[z-a]llo|hxllo|true", "h[z-a]llo|h*llo|false",
            "h\\*llo|h*llo|true", "h\\*llo|hello|false", "[[]x]|[x]|true", "a\\\\b|a\\b|true",
            "h[e|hello|false", "h[a-]llo|hallo|false", "H*|hello|false", "*l*|lst|true",
            "?|a|true", "?|ab|false", "??|ab|true", "*o|hello|true", "h**o|hello|true", "*x]|[x]|true",
            "[]x]|x|false", "''|a|false", "*|''|false", "''|''|true", "\\|\\|true",
    })
    void matchesLikeRedis(String pattern, String string, boolean expected) {
        assertEquals(expected, Glob.matches(pattern.getBytes(), string.getBytes()));
    }
}
