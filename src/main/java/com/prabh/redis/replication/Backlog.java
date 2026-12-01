package com.prabh.redis.replication;

// the last `capacity` bytes of the replication stream, as a ring. a replica that reconnects asking
// for an offset still in here gets just the bytes it missed instead of a whole new snapshot
final class Backlog {
    private final byte[] ring;
    private long end;      // stream offset just past the newest byte

    Backlog(int capacity) {
        this.ring = new byte[capacity];
    }

    void append(byte[] bytes) {
        // only the newest `capacity` bytes can matter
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

    // the stream from `offset` to now, or null if it's already been overwritten (or is in the future)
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
