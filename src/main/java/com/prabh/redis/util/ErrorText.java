package com.prabh.redis.util;

import java.io.ByteArrayOutputStream;

public final class ErrorText {
    private ErrorText() {
    }

    // for errors that quote what the client sent: redis stops at a NUL (it's a C string there)
    // and swaps CR/LF for spaces so the error stays on one line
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
