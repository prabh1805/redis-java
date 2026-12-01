package com.prabh.redis.replication;

// ring of the last `capacity` stream bytes, for partial resync
final class Backlog {
    private final byte[] ring;
    private long end;

    Backlog(int capacity) {
        this.ring = new byte[capacity];
    }

    void append(byte[] bytes) {
        int skip = Math.max(0, bytes.length - ring.length);
        long offset = end + skip;
        for (int i = skip; i < bytes.length; ) {
            int at = (int) (offset % ring.length);
            int n = Math.min(bytes.length - i, ring.length - at);
            System.arraycopy(bytes, i, ring, at, n);
            i += n;
            offset += n;
        }
        end += bytes.length;
    }

    long start() {
        return Math.max(0, end - ring.length);
    }

    long end() {
        return end;
    }

    // null if already overwritten
    byte[] from(long offset) {
        if (offset < start() || offset > end) {
            return null;
        }
        byte[] out = new byte[(int) (end - offset)];
        for (int i = 0; i < out.length; ) {
            int at = (int) ((offset + i) % ring.length);
            int n = Math.min(out.length - i, ring.length - at);
            System.arraycopy(ring, at, out, i, n);
            i += n;
        }
        return out;
    }
}
