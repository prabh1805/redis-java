package com.prabh.redis.admin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JsonTest {

    @Test
    void escapesWhatJsonNeedsEscaped() {
        assertEquals("\"a\\\"b\\\\c\\nd\\te\\u0001\"", Json.string("a\"b\\c\nd\te\u0001"));
    }

    @Test
    void utf8BytesComeOutAsText() {
        assertEquals("\"héllo\"", Json.bytes("héllo".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    @Test
    void nonUtf8BytesComeOutAsBase64() {
        assertEquals("{\"base64\":\"/wA=\"}", Json.bytes(new byte[]{(byte) 0xFF, 0x00}));
    }
}
