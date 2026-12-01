package com.prabh.redis.command;

import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CommandRegistryTest {

    private static Command named(String name) {
        return new Command() {
            public String name() {
                return name;
            }

            public int arity() {
                return 1;
            }

            public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) {
            }
        };
    }

    @Test
    void looksCommandsUpByName() {
        Command foo = named("foo");
        Command bar = named("bar");

        CommandRegistry registry = new CommandRegistry(List.of(foo, bar));

        assertSame(foo, registry.get("foo"));
        assertSame(bar, registry.get("bar"));
    }

    @Test
    void returnsNullForAnUnregisteredName() {
        assertNull(new CommandRegistry(List.of(named("foo"))).get("nosuch"));
    }

    @Test
    void rejectsTwoCommandsWithTheSameName() {
        assertThrows(IllegalArgumentException.class,
                () -> new CommandRegistry(List.of(named("foo"), named("foo"))));
    }
}
