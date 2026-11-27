package com.prabh.redis.store;

import java.util.LinkedList;

public class ListValue implements Value {

    private LinkedList<byte[]> list = new LinkedList<>();

    public ListValue(LinkedList<byte[]> value) {
        this.list = value;
    }

    @Override
    public Type type() {
        return Type.LIST;
    }
}
