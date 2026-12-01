package com.prabh.redis.command;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ArgumentsTest {

    @ParameterizedTest
    @ValueSource(strings = {"0", "1", "-1", "42", "-9000", "9223372036854775807", "-9223372036854775808"})
    void acceptsWhatRedisAccepts(String s) {
        assertEquals(Long.parseLong(s), Arguments.parseLong(s.getBytes()));
    }

    // every one of these is rejected by real redis
    @ParameterizedTest
    @ValueSource(strings = {"", "-", "-0", "00", "01", "+2", " 1", "1 ", "1e2", "1.0", "x",
            "9223372036854775808", "-9223372036854775809", "99999999999999999999", "١"})
    void rejectsWhatRedisRejects(String s) {
        assertNull(Arguments.parseLong(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
}
