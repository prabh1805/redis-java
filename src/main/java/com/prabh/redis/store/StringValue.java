package com.prabh.redis.store;

public class StringValue implements Value {

    private final byte[] value;

    public StringValue(byte[] value) {
        this.value = value;
    }

    public byte[] bytes() {
        return value;
    }

    @Override
    public Type type() {
        return Type.STRING;
    }
}