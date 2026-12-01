package com.prabh.redis.protocol;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class RespWriter {
    private static final byte[] CRLF = {'\r', '\n'};

    private final OutputStream out;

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

    // For messages that quote client bytes; the caller must have removed CR and LF.
    public void writeError(byte[] msg) throws IOException {
        out.write('-');
        out.write(msg);
        out.write(CRLF);
    }

    public void writeBulkString(byte[] data) throws IOException {
        String res = "$" + String.valueOf(data.length) + "\r\n";
        out.write(res.getBytes(StandardCharsets.UTF_8));
        out.write(data);
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }


    public void writeNull() throws IOException {
        out.write("$-1\r\n".getBytes(StandardCharsets.UTF_8));
    }

    /** A RESP array of bulk strings; an empty list is written as the empty array {@code *0}. */
    public void writeArray(List<byte[]> items) throws IOException {
        out.write(("*" + items.size() + "\r\n").getBytes(StandardCharsets.US_ASCII));
        for (byte[] item : items) {
            writeBulkString(item);
        }
    }

    /** The null array {@code *-1}, which Redis uses for e.g. LPOP with a count on a missing key. */
    public void writeNullArray() throws IOException {
        out.write("*-1\r\n".getBytes(StandardCharsets.US_ASCII));
    }

    public void writeInteger(long num) throws IOException{
        String res = ":" + num + "\r\n";
        out.write(res.getBytes(StandardCharsets.UTF_8));
    }

    public void flush() throws IOException {
        out.flush();
    }


}