package com.prabh.redis.protocol;

import com.prabh.redis.net.ByteReader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class RespParser {
    // same limit redis uses for a line without a newline in inline mode
    private static final int INLINE_MAX = 64 * 1024;

    private final ByteReader byteReader;

    public RespParser(ByteReader byteReader) {
        this.byteReader = byteReader;
    }

    private int readMidCommand() throws IOException {
        int b = byteReader.read();
        if (b == -1) {
            throw new IOException("Client disconnected mid-command");
        }
        return b;
    }

    // a length line: digits then CRLF. a leading '-' only where the caller allows it (array counts).
    // any other junk gets the caller's redis error text
    private long readLength(String error, boolean allowNegative) throws IOException {
        int b = readMidCommand();
        boolean negative = allowNegative && b == '-';
        if (negative) {
            b = readMidCommand();
        }
        long res = 0;
        boolean sawDigit = false;
        while (b != '\r') {
            if (b < '0' || b > '9' || res > (Integer.MAX_VALUE - (b - '0')) / 10) {
                throw new ProtocolException(error);
            }
            sawDigit = true;
            res = res * 10 + b - '0';
            b = readMidCommand();
        }
        if (!sawDigit) {
            throw new ProtocolException(error);
        }
        // stricter than redis, which just assumes the LF is there
        if (readMidCommand() != '\n') {
            throw new ProtocolException("expected LF after length");
        }
        return negative ? -res : res;
    }

    // null when the client has closed cleanly. an empty list means "nothing to run" (blank inline
    // line, *0, *-1) - the caller sends no reply for those, same as redis
    public List<byte[]> readCommand() throws IOException {
        int type = byteReader.read();
        if (type == -1) {
            return null;          // client closed cleanly, nothing more coming
        }
        if (type != '*') {
            return readInline(type);
        }

        long count = readLength("invalid multibulk length", true);
        List<byte[]> command = new ArrayList<>();
        for (long i = 0; i < count; i++) {
            int elementType = readMidCommand();
            if (elementType != '$') {
                throw new ProtocolException("expected '$', got '" + printable(elementType) + "'");
            }
            long length = readLength("invalid bulk length", false);
            if (length > 16 * 1024 * 1024) {
                throw new ProtocolException("invalid bulk length");
            }
            command.add(byteReader.readN((int) length));

            // also stricter than redis, which skips two bytes without looking at them
            if (readMidCommand() != '\r') {
                throw new ProtocolException("expected CR after bulk string");
            }
            if (readMidCommand() != '\n') {
                throw new ProtocolException("expected LF after bulk string");
            }
        }
        return command;
    }

    // the inline protocol: what you get typing into telnet. one line, split on whitespace,
    // with redis's quoting rules. redis-cli --pipe also ends with an empty line, which lands here
    private List<byte[]> readInline(int first) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b = first;
        // redis finds the newline with strchr, which stops at a NUL - so once a NUL shows up the line
        // never ends for redis and it just waits until 64KB pile up. copying that
        boolean sawNul = false;
        while (b != '\n' || sawNul) {
            if (line.size() >= INLINE_MAX) {
                throw new ProtocolException("too big inline request");
            }
            sawNul |= b == 0;
            line.write(b);
            b = readMidCommand();
        }
        byte[] bytes = line.toByteArray();
        int end = bytes.length;
        if (end > 0 && bytes[end - 1] == '\r') {
            end--;
        }
        List<byte[]> args = InlineSplitter.split(bytes, end);
        if (args == null) {
            throw new ProtocolException("unbalanced quotes in request");
        }
        return args;
    }

    // the byte goes back inside an error line, so CR/LF can't go through as they are
    private static char printable(int b) {
        return b == '\r' || b == '\n' ? ' ' : (char) b;
    }
}
