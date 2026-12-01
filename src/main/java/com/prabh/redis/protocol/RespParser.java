package com.prabh.redis.protocol;

import com.prabh.redis.net.ByteReader;

import java.io.IOException;
import java.util.List;

// blocking wrapper around RespDecoder
public class RespParser {
    private final ByteReader byteReader;
    private final RespDecoder decoder = new RespDecoder();
    private final byte[] chunk = new byte[16 * 1024];

    public RespParser(ByteReader byteReader) {
        this.byteReader = byteReader;
    }

    // null when the client closed cleanly
    public List<byte[]> readCommand() throws IOException {
        while (true) {
            List<byte[]> command = decoder.next();
            if (command != null) {
                return command;
            }
            int n = byteReader.readSome(chunk);
            if (n == -1) {
                if (decoder.idle()) {
                    return null;
                }
                throw new IOException("Client disconnected mid-command");
            }
            decoder.feed(chunk, 0, n);
        }
    }

    public long completedBytes() {
        return decoder.completedBytes();
    }
}
