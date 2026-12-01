package com.prabh.redis.protocol;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

// port of redis's sdssplitargs: splits an inline command line into arguments.
//   - whitespace separates arguments
//   - "double quotes" take \n \r \t \b \a \xHH and \<anything> escapes
//   - 'single quotes' only take \'
//   - a closing quote has to be followed by whitespace or the end of the line
// returns null for unbalanced quotes
final class InlineSplitter {
    private InlineSplitter() {
    }

    static List<byte[]> split(byte[] line, int end) {
        List<byte[]> args = new ArrayList<>();
        int p = 0;
        while (true) {
            while (p < end && isSpace(line[p])) {
                p++;
            }
            // redis works on a C string, so a NUL ends the line
            if (p >= end || line[p] == 0) {
                return args;
            }
            ByteArrayOutputStream arg = new ByteArrayOutputStream();
            boolean inDouble = false;
            boolean inSingle = false;
            boolean done = false;
            while (!done) {
                int c = p < end ? line[p] & 0xFF : 0;
                if (inDouble) {
                    if (c == '\\' && p + 3 < end && line[p + 1] == 'x' && isHex(line[p + 2]) && isHex(line[p + 3])) {
                        arg.write(hex(line[p + 2]) * 16 + hex(line[p + 3]));
                        p += 3;
                    } else if (c == '\\' && p + 1 < end && line[p + 1] != 0) {
                        p++;
                        arg.write(unescape(line[p]));
                    } else if (c == '"') {
                        if (p + 1 < end && line[p + 1] != 0 && !isSpace(line[p + 1])) {
                            return null;
                        }
                        done = true;
                    } else if (c == 0) {
                        return null;
                    } else {
                        arg.write(c);
                    }
                } else if (inSingle) {
                    if (c == '\\' && p + 1 < end && line[p + 1] == '\'') {
                        p++;
                        arg.write('\'');
                    } else if (c == '\'') {
                        if (p + 1 < end && line[p + 1] != 0 && !isSpace(line[p + 1])) {
                            return null;
                        }
                        done = true;
                    } else if (c == 0) {
                        return null;
                    } else {
                        arg.write(c);
                    }
                } else if (c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == 0) {
                    done = true;
                } else if (c == '"') {
                    inDouble = true;
                } else if (c == '\'') {
                    inSingle = true;
                } else {
                    arg.write(c);
                }
                if (p < end) {
                    p++;
                }
            }
            args.add(arg.toByteArray());
        }
    }

    private static int unescape(byte b) {
        return switch (b) {
            case 'n' -> '\n';
            case 'r' -> '\r';
            case 't' -> '\t';
            case 'b' -> '\b';
            case 'a' -> 7;
            default -> b & 0xFF;
        };
    }

    // C's isspace
    private static boolean isSpace(byte b) {
        return b == ' ' || b == '\t' || b == '\n' || b == 0x0B || b == '\f' || b == '\r';
    }

    private static boolean isHex(byte b) {
        return (b >= '0' && b <= '9') || (b >= 'a' && b <= 'f') || (b >= 'A' && b <= 'F');
    }

    private static int hex(byte b) {
        if (b <= '9') {
            return b - '0';
        }
        return (b | 0x20) - 'a' + 10;
    }
}
