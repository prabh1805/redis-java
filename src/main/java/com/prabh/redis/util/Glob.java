package com.prabh.redis.util;

// redis's glob matcher (stringmatchlen in util.c), ported line for line so KEYS / SCAN MATCH agree
// with redis on the odd cases too: [z-a] works backwards, an unclosed [ matches nothing, \ escapes.
// bytes are signed like C's char on the platforms redis usually runs on
public final class Glob {
    private Glob() {
    }

    // KEYS and SCAN skip matching entirely for a lone "*" - which matters for the empty key, since the
    // matcher itself says "*" doesn't match "". this is the shortcut they share
    public static boolean matchesAll(byte[] pattern) {
        return pattern.length == 1 && pattern[0] == '*';
    }

    public static boolean matches(byte[] pattern, byte[] string) {
        return match(pattern, 0, pattern.length, string, 0, string.length, new boolean[1], 0);
    }

    private static boolean match(byte[] pat, int p, int patLen, byte[] str, int s, int strLen,
                                 boolean[] skipLongerMatches, int nesting) {
        // redis's guard against patterns built to blow the stack
        if (nesting > 1000) {
            return false;
        }
        while (patLen > 0 && strLen > 0) {
            switch (pat[p]) {
                case '*' -> {
                    while (patLen > 1 && pat[p + 1] == '*') {
                        p++;
                        patLen--;
                    }
                    if (patLen == 1) {
                        return true;
                    }
                    while (strLen > 0) {
                        if (match(pat, p + 1, patLen - 1, str, s, strLen, skipLongerMatches, nesting + 1)) {
                            return true;
                        }
                        if (skipLongerMatches[0]) {
                            return false;
                        }
                        s++;
                        strLen--;
                    }
                    // nothing after this * matched anywhere in the rest - earlier *s can't help either
                    skipLongerMatches[0] = true;
                    return false;
                }
                case '?' -> {
                    s++;
                    strLen--;
                }
                case '[' -> {
                    p++;
                    patLen--;
                    boolean not = patLen > 0 && pat[p] == '^';
                    if (not) {
                        p++;
                        patLen--;
                    }
                    boolean matched = false;
                    while (true) {
                        byte c = patLen > 0 ? pat[p] : 0;
                        if (c == '\\' && patLen >= 2) {
                            p++;
                            patLen--;
                            if (pat[p] == str[s]) {
                                matched = true;
                            }
                        } else if (c == ']') {
                            break;
                        } else if (patLen == 0) {
                            p--;
                            patLen++;
                            break;
                        } else if (patLen >= 3 && pat[p + 1] == '-') {
                            int start = pat[p];
                            int end = pat[p + 2];
                            if (start > end) {
                                int t = start;
                                start = end;
                                end = t;
                            }
                            p += 2;
                            patLen -= 2;
                            if (str[s] >= start && str[s] <= end) {
                                matched = true;
                            }
                        } else if (c == str[s]) {
                            matched = true;
                        }
                        p++;
                        patLen--;
                    }
                    if (not) {
                        matched = !matched;
                    }
                    if (!matched) {
                        return false;
                    }
                    s++;
                    strLen--;
                }
                default -> {
                    if (pat[p] == '\\' && patLen >= 2) {
                        p++;
                        patLen--;
                    }
                    if (pat[p] != str[s]) {
                        return false;
                    }
                    s++;
                    strLen--;
                }
            }
            p++;
            patLen--;
            if (strLen == 0) {
                while (patLen > 0 && pat[p] == '*') {
                    p++;
                    patLen--;
                }
                break;
            }
        }
        return patLen == 0 && strLen == 0;
    }
}
