package com.prabh.redis.protocol;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class RespWriter {
    private static final byte[] CRLF = {'\r', '\n'};

    private final OutputStream out;

    // how many error replies went out - lets the handler tell whether a write actually happened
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
        String res = "$" + String.valueOf(data.length) + "\r\n";
        out.write(res.getBytes(StandardCharsets.UTF_8));
        out.write(data);
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }


    public void writeNull() throws IOException {
        out.write("$-1\r\n".getBytes(StandardCharsets.UTF_8));
    }

    // for nested replies like SCAN's [cursor, [keys...]] - the caller writes the elements
    public void writeArrayHeader(int length) throws IOException {
        out.write(("*" + length + "\r\n").getBytes(StandardCharsets.US_ASCII));
    }

    public void writeArray(List<byte[]> items) throws IOException {
        writeArrayHeader(items.size());
        for (byte[] item : items) {
            writeBulkString(item);
        }
    }

    // redis sends this for things like LPOP key 2 on a missing key
    public void writeNullArray() throws IOException {
        out.write("*-1\r\n".getBytes(StandardCharsets.US_ASCII));
    }

    public void writeInteger(long num) throws IOException{
        String res = ":" + num + "\r\n";
        out.write(res.getBytes(StandardCharsets.UTF_8));
    }

    public long errorsWritten() {
        return errors;
    }

    public void flush() throws IOException {
        out.flush();
    }


}