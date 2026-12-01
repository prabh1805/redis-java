package com.prabh.redis.store;

import java.util.LinkedList;

public class ListValue implements Value {

    private final LinkedList<byte[]> list = new LinkedList<>();

    @Override
    public Type type() {
        return Type.LIST;
    }
}