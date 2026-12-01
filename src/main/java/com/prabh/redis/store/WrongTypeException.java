package com.prabh.redis.store;

// CommandHandler catches this and sends the WRONGTYPE error, so commands never write it themselves
public class WrongTypeException extends RuntimeException {
    public WrongTypeException() {
        super("WRONGTYPE Operation against a key holding the wrong kind of value", null, false, false);
    }
}
