package com.prabh.redis.protocol;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

// push decoder: feed() bytes, call next() until it returns null.
// stricter than redis about CRLF. once it throws it's done
public class RespDecoder {
    private static final int INLINE_MAX = 64 * 1024;
    private static final int BULK_MAX = 16 * 1024 * 1024;

    private enum State { START, INLINE, COUNT, ELEMENT, BULK_LENGTH, LENGTH_LF, BULK_DATA, BULK_CR, BULK_LF }

    private byte[] buf = new byte[4096];
    private int start;
    private int end;
    // where the aof loader cuts a torn file
    private long completed;
    private long decoded;

    private State state = State.START;
    private boolean countLine;
    private long length;
    private boolean sawDigit;
    private boolean negative;
    private boolean firstChar;
    private long remaining;
    private List<byte[]> args;
    // grows as bytes arrive, so a bare 16MB header doesn't allocate 16MB
    private byte[] bulk;
    private int bulkFilled;
    private int bulkLength;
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

    // for tests
    int bulkCapacity() {
        return bulk == null ? 0 : bulk.length;
    }

    // null = need more. empty list = nothing to run (blank line, *0, *-1)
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
                    // redis skips these two bytes without checking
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

    // redis uses strchr, so after a NUL the line never ends till 64KB. copying that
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

    private static char printable(byte b) {
        return b == '\r' || b == '\n' ? ' ' : (char) (b & 0xFF);
    }
}
