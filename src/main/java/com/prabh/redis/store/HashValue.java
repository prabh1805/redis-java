package com.prabh.redis.store;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class HashValue implements Value {

    // linked so HGETALL order matches redis for small hashes
    private final LinkedHashMap<Key, byte[]> fields = new LinkedHashMap<>();

    @Override
    public Type type() {
        return Type.HASH;
    }

    public boolean put(byte[] field, byte[] value) {
        return fields.put(new Key(field), value) == null;
    }

    public byte[] get(byte[] field) {
        return fields.get(new Key(field));
    }

    public boolean remove(byte[] field) {
        return fields.remove(new Key(field)) != null;
    }

    public boolean isEmpty() {
        return fields.isEmpty();
    }

    public int size() {
        return fields.size();
    }

    public List<byte[]> fieldsAndValues(int limit) {
        List<byte[]> result = new ArrayList<>();
        for (Map.Entry<Key, byte[]> entry : fields.entrySet()) {
            if (result.size() >= limit * 2) {
                break;
            }
            result.add(entry.getKey().bytes());
            result.add(entry.getValue());
        }
        return result;
    }

    public List<byte[]> fieldsAndValues() {
        List<byte[]> result = new ArrayList<>(fields.size() * 2);
        for (Map.Entry<Key, byte[]> entry : fields.entrySet()) {
            result.add(entry.getKey().bytes());
            result.add(entry.getValue());
        }
        return result;
    }
}
