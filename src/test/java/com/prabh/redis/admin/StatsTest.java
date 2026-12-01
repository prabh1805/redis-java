package com.prabh.redis.admin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StatsTest {

    @Test
    void opsPerSecIsTheChangeSinceTheLastSample() {
        Stats stats = new Stats();
        for (int i = 0; i < 5; i++) {
            stats.commandProcessed();
        }
        stats.sample();
        assertEquals(5, stats.opsPerSec());
        stats.commandProcessed();
        stats.sample();
        assertEquals(1, stats.opsPerSec());
        stats.sample();
        assertEquals(0, stats.opsPerSec());
        assertEquals(6, stats.commandsProcessed());
    }

    @Test
    void countsClientsInAndOut() {
        Stats stats = new Stats();
        stats.clientConnected();
        stats.clientConnected();
        stats.clientDisconnected();
        assertEquals(1, stats.connectedClients());
    }
}
