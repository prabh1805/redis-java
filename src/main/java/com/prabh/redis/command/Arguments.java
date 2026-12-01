package com.prabh.redis.command;

public final class Arguments {
    public static final String NOT_AN_INTEGER = "ERR value is not an integer or out of range";

    private Arguments() {
    }

    // same rules as redis's string2ll: "0", or optional '-' then a 1-9 digit then digits.
    // no '+', no spaces, no leading zeros, no "-0". null if it isn't one.
    public static Long parseLong(byte[] bytes) {
        if (bytes.length == 1 && bytes[0] == '0') {
            return 0L;
        }
        boolean negative = bytes.length > 0 && bytes[0] == '-';
        int start = negative ? 1 : 0;
        if (start >= bytes.length || bytes[start] < '1' || bytes[start] > '9') {
            return null;
        }
        // build it up negative so Long.MIN_VALUE fits
        long value = 0;
        for (int i = start; i < bytes.length; i++) {
            byte b = bytes[i];
            if (b < '0' || b > '9') {
                return null;
            }
            int digit = b - '0';
            if (value < (Long.MIN_VALUE + digit) / 10) {
                return null;
            }
            value = value * 10 - digit;
        }
        if (negative) {
            return value;
        }
        return value == Long.MIN_VALUE ? null : -value;
    }
}
