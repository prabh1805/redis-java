package com.prabh.redis;

import com.prabh.redis.persistence.Aof;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ConfigTest {

    @Test
    void defaultsLikeRedis() {
        Config c = Config.parse(new String[0]);
        assertEquals(6379, c.port());
        assertEquals(8080, c.adminPort());
        assertFalse(c.appendOnly());
        assertEquals(Aof.Fsync.EVERYSEC, c.fsync());
        assertEquals(Config.Io.EVENTLOOP, c.io());
    }

    @Test
    void picksTheIoModel() {
        assertEquals(Config.Io.EVENTLOOP, Config.parse(new String[]{"--io", "eventloop"}).io());
        assertEquals(Config.Io.THREADS, Config.parse(new String[]{"--io", "threads"}).io());
        assertThrows(IllegalArgumentException.class, () -> Config.parse(new String[]{"--io", "fibers"}));
    }

    @Test
    void readsRedisStyleFlags() {
        Config c = Config.parse(new String[]{"--port", "7000", "--admin-port", "0", "--appendonly", "yes",
                "--appendfsync", "always", "--dir", "/tmp/x"});
        assertEquals(7000, c.port());
        assertEquals(0, c.adminPort());
        assertTrue(c.appendOnly());
        assertEquals(Aof.Fsync.ALWAYS, c.fsync());
        assertEquals(Path.of("/tmp/x"), c.dir());
    }

    @Test
    void rejectsNonsense() {
        assertThrows(IllegalArgumentException.class, () -> Config.parse(new String[]{"--appendonly", "maybe"}));
        assertThrows(IllegalArgumentException.class, () -> Config.parse(new String[]{"--bogus", "1"}));
        assertThrows(IllegalArgumentException.class, () -> Config.parse(new String[]{"--port"}));
        assertThrows(IllegalArgumentException.class, () -> Config.parse(new String[]{"--appendfsync", "sometimes"}));
    }
}
