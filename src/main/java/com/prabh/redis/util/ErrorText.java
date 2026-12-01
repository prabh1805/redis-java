package com.prabh.redis.util;

import java.io.ByteArrayOutputStream;

public final class ErrorText {
    private ErrorText() {
    }

    // cut at NUL and swap CR/LF for spaces, like redis
    public static void appendClientBytes(ByteArrayOutputStream out, byte[] bytes, int limit) {
        for (int i = 0; i < bytes.length && i < limit; i++) {
            byte b = bytes[i];
            if (b == 0) {
                return;
            }
            out.write(b == '\r' || b == '\n' ? ' ' : b);
        }
    }
}
