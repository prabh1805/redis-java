package com.prabh.redis.util;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Numbers {
    public static final String NOT_AN_INTEGER = "ERR value is not an integer or out of range";
    public static final String NOT_A_FLOAT = "ERR value is not a valid float";

    // what C's strtod reads, minus nan (redis rejects that everywhere). groups: 1 = mantissa
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?");
    private static final Pattern HEX = Pattern.compile("[+-]?0[xX]([0-9a-fA-F]+\\.?[0-9a-fA-F]*|\\.[0-9a-fA-F]+)([pP][+-]?\\d+)?");
    private static final Pattern INFINITY = Pattern.compile("([+-]?)(?i:inf|infinity)");

    private Numbers() {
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

    // a score as ZADD reads it (redis's getDoubleFromObject): strtod, but the whole thing has to be
    // the number, no leading space, no nan, and no overflow/underflow to inf or 0. null if bad
    public static Double parseScore(byte[] bytes) {
        String s = new String(bytes, StandardCharsets.ISO_8859_1);
        if (s.isEmpty() || isCSpace(s.charAt(0))) {
            return null;
        }
        Double value = strtod(s);
        if (value == null) {
            return null;
        }
        boolean wroteInfinity = INFINITY.matcher(s).matches();
        if (value.isInfinite() && !wroteInfinity) {
            return null;
        }
        if (value == 0 && hasNonZeroDigit(s)) {
            return null;
        }
        return value;
    }

    // a ZRANGEBYSCORE bound, '(' already stripped. redis only checks that strtod stopped at the end of
    // the C string, so leading spaces are fine, "" is 0, a NUL ends it and 1e400 is just inf
    public static Double parseRangeBound(byte[] bytes) {
        String s = new String(bytes, StandardCharsets.ISO_8859_1);
        int nul = s.indexOf('\0');
        if (nul >= 0) {
            s = s.substring(0, nul);
        }
        if (s.isEmpty()) {
            return 0.0;
        }
        int i = 0;
        while (i < s.length() && isCSpace(s.charAt(i))) {
            i++;
        }
        return strtod(s.substring(i));
    }

    // redis's d2string: whole numbers up to 2^62 print as integers, the rest as the shortest
    // digits that read back the same, in fpconv's plain-or-exponent layout
    public static String formatScore(double d) {
        if (Double.isNaN(d)) {
            return "nan";
        }
        if (Double.isInfinite(d)) {
            return d > 0 ? "inf" : "-inf";
        }
        if (d == 0) {
            return 1 / d < 0 ? "-0" : "0";
        }
        if (d >= (double) (-Long.MAX_VALUE / 2) && d <= (double) (Long.MAX_VALUE / 2) && d == (long) d) {
            return Long.toString((long) d);
        }
        // Double.toString already gives the shortest round-trip digits (java 19+)
        BigDecimal shortest = new BigDecimal(Double.toString(Math.abs(d))).stripTrailingZeros();
        // java always writes two digits (4.9E-324) even when one reads back the same (5e-324)
        if (shortest.precision() == 2) {
            BigDecimal one = shortest.round(new MathContext(1, RoundingMode.HALF_EVEN));
            if (Double.parseDouble(one.toString()) == Math.abs(d)) {
                shortest = one.stripTrailingZeros();
            }
        }
        String digits = shortest.unscaledValue().toString();
        int k = -shortest.scale();
        String sign = d < 0 ? "-" : "";
        return sign + fpconvLayout(digits, k);
    }

    // port of emit_digits in redis's fpconv_dtoa.c. value = digits * 10^k
    private static String fpconvLayout(String digits, int k) {
        int n = digits.length();
        int exp = Math.abs(k + n - 1);
        if (k >= 0 && exp < n + 7) {
            return digits + "0".repeat(k);
        }
        if (k < 0 && (k > -7 || exp < 4)) {
            int offset = n + k;
            if (offset <= 0) {
                return "0." + "0".repeat(-offset) + digits;
            }
            return digits.substring(0, offset) + "." + digits.substring(offset);
        }
        String mantissa = n > 1 ? digits.charAt(0) + "." + digits.substring(1) : digits;
        return mantissa + "e" + (k + n - 1 < 0 ? "-" : "+") + exp;
    }

    // the strtod forms redis takes, read with java. null if it isn't one of them
    private static Double strtod(String s) {
        Matcher inf = INFINITY.matcher(s);
        if (inf.matches()) {
            return inf.group(1).equals("-") ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        }
        Matcher hex = HEX.matcher(s);
        if (hex.matches()) {
            // java wants the p exponent, C doesn't
            return Double.parseDouble(hex.group(2) == null ? s + "p0" : s);
        }
        if (DECIMAL.matcher(s).matches()) {
            return Double.parseDouble(s);
        }
        return null;
    }

    // used to spot 1e-400: it reads as 0 but wasn't written as 0
    private static boolean hasNonZeroDigit(String s) {
        Matcher hex = HEX.matcher(s);
        String mantissa;
        if (hex.matches()) {
            mantissa = hex.group(1);
        } else {
            Matcher dec = DECIMAL.matcher(s);
            mantissa = dec.matches() ? dec.group(1) : "";
        }
        return mantissa.chars().anyMatch(c -> c != '0' && c != '.');
    }

    // C's isspace in the default locale
    private static boolean isCSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == 0x0B || c == '\f' || c == '\r';
    }
}
