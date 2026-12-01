package com.prabh.redis.net;

import java.io.IOException;
import java.io.InputStream;

public class ByteReader {
    private InputStream source;
    private byte[] tray = new byte[8192];
    private int position = 0;
    private int filled = 0;
    // bytes handed out so far - AOF replay uses it to find where the last whole command ended
    private long consumed;

    public ByteReader(InputStream source) {
        this.source = source;
    }

    public int read() throws IOException {
        if(position >= filled) {
            filled = source.read(tray);
            position = 0;
            if(filled == -1) {
                return -1;
            }
        }
        // without the mask, byte 255 returns -1 and looks like a disconnect
        consumed++;
        return tray[position++] & 0xFF;
    }

    public long consumed() {
        return consumed;
    }

    // whatever is available, up to dst.length, blocking only if nothing is buffered. -1 at the end
    public int readSome(byte[] dst) throws IOException {
        if (position >= filled) {
            filled = source.read(tray);
            position = 0;
            if (filled == -1) {
                return -1;
            }
        }
        int n = Math.min(dst.length, filled - position);
        System.arraycopy(tray, position, dst, 0, n);
        position += n;
        consumed += n;
        return n;
    }
}
