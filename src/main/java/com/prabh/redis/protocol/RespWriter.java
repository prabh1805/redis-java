package com.prabh.redis.protocol;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class RespWriter {
    private static final byte[] CRLF = {'\r', '\n'};
    private static final byte[] NULL_BULK = {'$', '-', '1', '\r', '\n'};
    private static final byte[] NULL_ARRAY = {'*', '-', '1', '\r', '\n'};

    // headers built as bytes, going through a String showed up at ~12% cpu
    private final byte[] header = new byte[24];

    private final OutputStream out;

    private long errors;

    public RespWriter(OutputStream out) {
        this.out = out;
    }


    public void writeSimpleString(String s) throws IOException {
        String res = "+" + s + "\r\n";
        out.write(res.getBytes(StandardCharsets.UTF_8));
    }


    public void writeError(String msg) throws IOException {
        writeError(msg.getBytes(StandardCharsets.UTF_8));
    }

    // for errors that echo client bytes back - caller strips CR/LF first
    public void writeError(byte[] msg) throws IOException {
        errors++;
        out.write('-');
        out.write(msg);
        out.write(CRLF);
    }

    public void writeBulkString(byte[] data) throws IOException {
        writeHeader('$', data.length);
        out.write(data);
        out.write(CRLF);
    }

    public void writeNull() throws IOException {
        out.write(NULL_BULK);
    }

    public void writeArrayHeader(int length) throws IOException {
        writeHeader('*', length);
    }

    public void writeArray(List<byte[]> items) throws IOException {
        writeArrayHeader(items.size());
        for (byte[] item : items) {
            writeBulkString(item);
        }
    }

    // redis sends this for things like LPOP key 2 on a missing key
    public void writeNullArray() throws IOException {
        out.write(NULL_ARRAY);
    }

    public void writeInteger(long num) throws IOException {
        writeHeader(':', num);
    }

    private void writeHeader(char type, long n) throws IOException {
        int len = header(header, type, n);
        out.write(header, 0, len);
    }

    // also used by the aof. 24 bytes fits any long
    public static int header(byte[] buf, char type, long n) {
        int at = buf.length;
        buf[--at] = '\n';
        buf[--at] = '\r';
        long v = n;
        boolean negative = v < 0;
        do {
            buf[--at] = (byte) ('0' + Math.abs(v % 10));
            v /= 10;
        } while (v != 0);
        if (negative) {
            buf[--at] = '-';
        }
        buf[--at] = (byte) type;
        int len = buf.length - at;
        System.arraycopy(buf, at, buf, 0, len);
        return len;
    }

    public long errorsWritten() {
        return errors;
    }

    public void flush() throws IOException {
        out.flush();
    }


}