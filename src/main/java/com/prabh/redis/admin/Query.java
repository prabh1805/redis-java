package com.prabh.redis.admin;

import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.Map;

// query strings decoded straight to bytes - keys are binary, so %FF has to stay the byte 0xFF
// rather than going through a String and coming out as something else
final class Query {
    private Query() {
    }

    static Map<String, byte[]> parse(String rawQuery) {
        Map<String, byte[]> params = new HashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return params;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            String name = new String(decode(eq < 0 ? pair : pair.substring(0, eq)), java.nio.charset.StandardCharsets.UTF_8);
            params.put(name, eq < 0 ? new byte[0] : decode(pair.substring(eq + 1)));
        }
        return params;
    }

    static byte[] decode(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && isHex(s, i + 1) && isHex(s, i + 2)) {
                out.write(Integer.parseInt(s.substring(i + 1, i + 3), 16));
                i += 2;
            } else if (c == '+') {
                out.write(' ');
            } else {
                // the raw query is ASCII, but be safe with anything else
                out.writeBytes(String.valueOf(c).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        return out.toByteArray();
    }

    private static boolean isHex(String s, int i) {
        return i < s.length() && Character.digit(s.charAt(i), 16) >= 0;
    }
}
