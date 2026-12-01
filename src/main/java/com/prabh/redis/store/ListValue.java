package com.prabh.redis.store;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.ListIterator;

public class ListValue implements Value {

    private final LinkedList<byte[]> list = new LinkedList<>();

    @Override
    public Type type() {
        return Type.LIST;
    }

    public void pushLeft(byte[] element) {
        list.addFirst(element);
    }

    public void pushRight(byte[] element) {
        list.addLast(element);
    }

    // null when empty
    public byte[] popLeft() {
        return list.pollFirst();
    }

    public byte[] popRight() {
        return list.pollLast();
    }

    public int size() {
        return list.size();
    }

    public boolean isEmpty() {
        return list.isEmpty();
    }

    // LRANGE rules: negative counts from the end, out of range gets clamped, stop is inclusive
    public List<byte[]> range(long start, long stop) {
        int size = list.size();
        if (start < 0) {
            start = Math.max(size + start, 0);
        }
        if (stop < 0) {
            stop = size + stop;
        }
        if (stop >= size) {
            stop = size - 1;
        }
        if (start > stop) {
            return List.of();
        }
        List<byte[]> result = new ArrayList<>((int) (stop - start + 1));
        // listIterator(i) walks in from whichever end is closer
        ListIterator<byte[]> it = list.listIterator((int) start);
        for (long i = start; i <= stop; i++) {
            result.add(it.next());
        }
        return result;
    }
}
