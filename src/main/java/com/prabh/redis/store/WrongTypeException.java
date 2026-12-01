package com.prabh.redis.store;

/**
 * Thrown when a command finds a key holding a different type than it works on. CommandHandler
 * turns it into Redis's WRONGTYPE error, so no command writes that reply itself.
 */
public class WrongTypeException extends RuntimeException {
    public WrongTypeException() {
        super("WRONGTYPE Operation against a key holding the wrong kind of value", null, false, false);
    }
}
