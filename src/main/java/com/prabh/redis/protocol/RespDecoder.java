package com.prabh.redis.protocol;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

// RESP requests, decoded from bytes as they turn up. feed() whatever the socket gave you, then call
// next() until it says null ("need more"). a non-blocking server gets requests in arbitrary pieces,
// so it can't pull bytes the way a blocking reader does; the blocking parser is now a loop around this.
//
// same rules as before: inline commands, 64KB inline limit, 16MB bulk limit, and framing stricter
// than redis (CRLF checked after lengths and bulk data). once it throws, it's done
public class RespDecoder {
    private static final int INLINE_MAX = 64 * 1024;
    private static final int BULK_MAX = 16 * 1024 * 1024;

    private enum State { START, INLINE, COUNT, ELEMENT, BULK_LENGTH, LENGTH_LF, BULK_DATA, BULK_CR, BULK_LF }

    // bytes fed but not yet decoded live in buf[start, end)
    private byte[] buf = new byte[4096];
    private int start;
    private int end;
    // bytes of input that make up whole requests so far - the AOF loader cuts a torn file here
    private long completed;
    private long decoded;

    private State state = State.START;
    // length line in progress
    private boolean countLine;
    private long length;
    private boolean sawDigit;
    private boolean negative;
    private boolean firstChar;
    // array in progress
    private long remaining;
    private List<byte[]> args;
    // bulk string in progress. starts small and doubles as bytes arrive, never past the declared
    // length - so a header on its own can't reserve 16MB (RJ-29)
    private byte[] bulk;
    private int bulkFilled;
    private int bulkLength;
    // inline line in progress
    private ByteArrayOutputStream line;
    private boolean sawNul;

    public void feed(byte[] bytes, int offset, int count) {
        if (end + count > buf.length) {
            int live = end - start;
            if (live + count <= buf.length / 2) {
                System.arraycopy(buf, start, buf, 0, live);
            } else {
                byte[] bigger = new byte[Math.max(buf.length * 2, live + count)];
                System.arraycopy(buf, start, bigger, 0, live);
                buf = bigger;
            }
            start = 0;
            end = live;
        }
        System.arraycopy(bytes, offset, buf, end, count);
        end += count;
    }

    // true when nothing is half-received - a client closing now is closing cleanly
    public boolean idle() {
        return state == State.START && start == end;
    }

    public long completedBytes() {
        return completed;
    }

    // RJ-29 check: how much memory the bulk string in progress is holding
    int bulkCapacity() {
        return bulk == null ? 0 : bulk.length;
    }

    // the next whole request, or null if more bytes are needed. an empty list means a request that
    // asks for nothing (blank inline line, *0, *-1): no reply, as in redis
    public List<byte[]> next() throws ProtocolException {
        while (start < end) {
            switch (state) {
                case START -> {
                    byte b = buf[start++];
                    decoded++;
                    if (b == '*') {
                        beginLength(true);
                        state = State.COUNT;
                    } else {
                        line = new ByteArrayOutputStream();
                        sawNul = false;
                        state = State.INLINE;
                        List<byte[]> done = inlineByte(b);
                        if (done != null) {
                            return finish(done);
                        }
                    }
                }
                case INLINE -> {
                    byte b = buf[start++];
                    decoded++;
                    List<byte[]> done = inlineByte(b);
                    if (done != null) {
                        return finish(done);
                    }
                }
                case COUNT, BULK_LENGTH -> lengthByte();
                case LENGTH_LF -> {
                    byte b = buf[start++];
                    decoded++;
                    // stricter than redis, which just assumes the LF is there
                    if (b != '\n') {
                        throw new ProtocolException("expected LF after length");
                    }
                    long value = negative ? -length : length;
                    if (countLine) {
                        if (value <= 0) {
                            return finish(List.of());
                        }
                        remaining = value;
                        args = new ArrayList<>((int) Math.min(value, 1024));
                        state = State.ELEMENT;
                    } else {
                        if (value > BULK_MAX) {
                            throw new ProtocolException("invalid bulk length");
                        }
                        bulkLength = (int) value;
                        bulk = new byte[Math.min(bulkLength, 1024)];
                        bulkFilled = 0;
                        state = bulkLength == 0 ? State.BULK_CR : State.BULK_DATA;
                    }
                }
                case ELEMENT -> {
                    byte b = buf[start++];
                    decoded++;
                    if (b != '$') {
                        throw new ProtocolException("expected '$', got '" + printable(b) + "'");
                    }
                    beginLength(false);
                    state = State.BULK_LENGTH;
                }
                case BULK_DATA -> {
                    int take = Math.min(end - start, bulkLength - bulkFilled);
                    if (bulkFilled + take > bulk.length) {
                        bulk = Arrays.copyOf(bulk, Math.min(bulkLength, Math.max(bulk.length * 2, bulkFilled + take)));
                    }
                    System.arraycopy(buf, start, bulk, bulkFilled, take);
                    bulkFilled += take;
                    start += take;
                    decoded += take;
                    if (bulkFilled == bulkLength) {
                        state = State.BULK_CR;
                    }
                }
                case BULK_CR -> {
                    byte b = buf[start++];
                    decoded++;
                    // also stricter than redis, which skips two bytes without looking at them
                    if (b != '\r') {
                        throw new ProtocolException("expected CR after bulk string");
                    }
                    state = State.BULK_LF;
                }
                case BULK_LF -> {
                    byte b = buf[start++];
                    decoded++;
                    if (b != '\n') {
                        throw new ProtocolException("expected LF after bulk string");
                    }
                    args.add(bulk.length == bulkLength ? bulk : Arrays.copyOf(bulk, bulkLength));
                    bulk = null;
                    if (--remaining == 0) {
                        return finish(args);
                    }
                    state = State.ELEMENT;
                }
            }
        }
        return null;
    }

    private void beginLength(boolean count) {
        countLine = count;
        length = 0;
        sawDigit = false;
        negative = false;
        firstChar = true;
    }

    // a length line: digits then CR. a leading '-' only on array counts; anything else is redis's error
    private void lengthByte() throws ProtocolException {
        byte b = buf[start++];
        decoded++;
        String error = countLine ? "invalid multibulk length" : "invalid bulk length";
        boolean first = firstChar;
        firstChar = false;
        if (first && countLine && b == '-') {
            negative = true;
            return;
        }
        if (b == '\r') {
            if (!sawDigit) {
                throw new ProtocolException(error);
            }
            state = State.LENGTH_LF;
            return;
        }
        if (b < '0' || b > '9' || length > (Integer.MAX_VALUE - (b - '0')) / 10) {
            throw new ProtocolException(error);
        }
        sawDigit = true;
        length = length * 10 + b - '0';
    }

    // one byte of an inline line; the split arguments once the line ends.
    // redis finds the newline with strchr, which stops at a NUL - so once a NUL shows up the line
    // never ends for redis and it just waits until 64KB pile up. copying that
    private List<byte[]> inlineByte(byte b) throws ProtocolException {
        if (b == '\n' && !sawNul) {
            byte[] bytes = line.toByteArray();
            int len = bytes.length;
            if (len > 0 && bytes[len - 1] == '\r') {
                len--;
            }
            List<byte[]> split = InlineSplitter.split(bytes, len);
            if (split == null) {
                throw new ProtocolException("unbalanced quotes in request");
            }
            return split;
        }
        if (line.size() >= INLINE_MAX) {
            throw new ProtocolException("too big inline request");
        }
        sawNul |= b == 0;
        line.write(b);
        return null;
    }

    private List<byte[]> finish(List<byte[]> command) {
        state = State.START;
        args = null;
        line = null;
        completed = decoded;
        return command;
    }

    // the byte goes back inside an error line, so CR/LF can't go through as they are
    private static char printable(byte b) {
        return b == '\r' || b == '\n' ? ' ' : (char) (b & 0xFF);
    }
}
