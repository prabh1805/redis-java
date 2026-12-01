package com.prabh.redis.persistence;

import com.prabh.redis.store.HashValue;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.ListValue;
import com.prabh.redis.store.ScoredMember;
import com.prabh.redis.store.SetValue;
import com.prabh.redis.store.StringValue;
import com.prabh.redis.store.Value;
import com.prabh.redis.store.ZSetValue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.CRC32;

// our snapshot file (decided: not RDB). everything big-endian, lengths as 4-byte ints:
//
//   "RJDB" version:1
//   per key:  type:1 (1 string, 2 list, 3 hash, 4 set, 5 zset)
//             key:bytes  deadline:8 (unix ms, -1 for no TTL)
//             string: bytes
//             list / set: count:4, then bytes each
//             hash: count:4, then field bytes, value bytes
//             zset: count:4, then member bytes, score:8 (the double's raw bits, so it comes back exact)
//   0xFF  crc32:8 of everything before it
//
// "bytes" is length:4 followed by that many bytes
public final class Snapshot {
    private static final byte[] MAGIC = {'R', 'J', 'D', 'B'};
    private static final int VERSION = 1;
    private static final int END = 0xFF;

    private Snapshot() {
    }

    // every live key, as a snapshot file's bytes. caller holds the keyspace lock - this is the pause
    public static byte[] serialize(Keyspace keyspace) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buf);
        try {
            out.write(MAGIC);
            out.writeByte(VERSION);
            keyspace.scan(0, Integer.MAX_VALUE, (key, value) -> {
                try {
                    writeEntry(out, key, value, keyspace.expiry(key));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            out.writeByte(END);
            CRC32 crc = new CRC32();
            crc.update(buf.toByteArray());
            out.writeLong(crc.getValue());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return buf.toByteArray();
    }

    private static void writeEntry(DataOutputStream out, Key key, Value value, Long deadline) throws IOException {
        switch (value) {
            case StringValue s -> {
                header(out, 1, key, deadline);
                bytes(out, s.bytes());
            }
            case ListValue l -> {
                header(out, 2, key, deadline);
                all(out, l.range(0, -1));
            }
            case HashValue h -> {
                header(out, 3, key, deadline);
                List<byte[]> pairs = h.fieldsAndValues();
                out.writeInt(pairs.size() / 2);
                for (byte[] b : pairs) {
                    bytes(out, b);
                }
            }
            case SetValue s -> {
                header(out, 4, key, deadline);
                all(out, s.members());
            }
            case ZSetValue z -> {
                header(out, 5, key, deadline);
                List<ScoredMember> members = z.range(0, -1);
                out.writeInt(members.size());
                for (ScoredMember m : members) {
                    bytes(out, m.member());
                    out.writeLong(Double.doubleToRawLongBits(m.score()));
                }
            }
            default -> throw new IllegalStateException("unknown value " + value);
        }
    }

    private static void header(DataOutputStream out, int type, Key key, Long deadline) throws IOException {
        out.writeByte(type);
        bytes(out, key.bytes());
        out.writeLong(deadline == null ? -1 : deadline);
    }

    private static void all(DataOutputStream out, List<byte[]> items) throws IOException {
        out.writeInt(items.size());
        for (byte[] b : items) {
            bytes(out, b);
        }
    }

    private static void bytes(DataOutputStream out, byte[] b) throws IOException {
        out.writeInt(b.length);
        out.write(b);
    }

    // loads a snapshot into an empty keyspace; returns the number of keys. a bad checksum or a
    // truncated file throws rather than starting with part of the data. keys whose deadline has
    // passed are skipped. caller holds the lock
    public static int load(Path path, Keyspace keyspace) throws IOException {
        return load(Files.readAllBytes(path), keyspace);
    }

    // same, from bytes that came over the network (a replica's full resync)
    public static int load(byte[] file, Keyspace keyspace) throws IOException {
        if (file.length < MAGIC.length + 1 + 1 + 8) {
            throw new IOException("snapshot too short");
        }
        CRC32 crc = new CRC32();
        crc.update(file, 0, file.length - 8);
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(file));
        byte[] magic = in.readNBytes(4);
        if (!java.util.Arrays.equals(magic, MAGIC) || in.readUnsignedByte() != VERSION) {
            throw new IOException("not a snapshot file (or a version this build doesn't read)");
        }
        long stored = new DataInputStream(new ByteArrayInputStream(file, file.length - 8, 8)).readLong();
        if (stored != crc.getValue()) {
            throw new IOException("snapshot checksum mismatch - the file is damaged");
        }
        int keys = 0;
        long now = keyspace.now();
        while (true) {
            int type = in.readUnsignedByte();
            if (type == END) {
                return keys;
            }
            Key key = new Key(readBytes(in));
            long deadline = in.readLong();
            Value value = switch (type) {
                case 1 -> new StringValue(readBytes(in));
                case 2 -> {
                    ListValue l = new ListValue();
                    for (int n = in.readInt(); n > 0; n--) {
                        l.pushRight(readBytes(in));
                    }
                    yield l;
                }
                case 3 -> {
                    HashValue h = new HashValue();
                    for (int n = in.readInt(); n > 0; n--) {
                        h.put(readBytes(in), readBytes(in));
                    }
                    yield h;
                }
                case 4 -> {
                    SetValue s = new SetValue();
                    for (int n = in.readInt(); n > 0; n--) {
                        s.add(readBytes(in));
                    }
                    yield s;
                }
                case 5 -> {
                    ZSetValue z = new ZSetValue();
                    for (int n = in.readInt(); n > 0; n--) {
                        byte[] member = readBytes(in);
                        z.add(member, Double.longBitsToDouble(in.readLong()));
                    }
                    yield z;
                }
                default -> throw new IOException("unknown entry type " + type);
            };
            if (deadline != -1 && now > deadline) {
                continue;
            }
            keyspace.set(key, value);
            if (deadline != -1) {
                keyspace.setExpiry(key, deadline);
            }
            keys++;
        }
    }

    private static byte[] readBytes(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0) {
            throw new IOException("negative length in snapshot");
        }
        return in.readNBytes(length);
    }
}
