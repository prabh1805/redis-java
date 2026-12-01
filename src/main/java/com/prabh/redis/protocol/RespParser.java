package com.prabh.redis.protocol;

import com.prabh.redis.net.ByteReader;

import java.io.IOException;
import java.util.List;

// the blocking side: reads whatever the socket has, feeds the decoder, hands back whole requests.
// all the protocol rules live in RespDecoder, shared with the event loop
public class RespParser {
    private final ByteReader byteReader;
    private final RespDecoder decoder = new RespDecoder();
    private final byte[] chunk = new byte[16 * 1024];

    public RespParser(ByteReader byteReader) {
        this.byteReader = byteReader;
    }

    // null when the client has closed cleanly. an empty list means "nothing to run" (blank inline
    // line, *0, *-1) - the caller sends no reply for those, same as redis
    public List<byte[]> readCommand() throws IOException {
        while (true) {
            List<byte[]> command = decoder.next();
            if (command != null) {
                return command;
            }
            int n = byteReader.readSome(chunk);
            if (n == -1) {
                if (decoder.idle()) {
                    return null;          // client closed cleanly, nothing more coming
                }
                throw new IOException("Client disconnected mid-command");
            }
            decoder.feed(chunk, 0, n);
        }
    }

    // bytes of input that made up whole requests - where the AOF loader cuts a torn file
    public long completedBytes() {
        return decoder.completedBytes();
    }
}
