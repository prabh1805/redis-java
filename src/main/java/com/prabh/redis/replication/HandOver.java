package com.prabh.redis.replication;

// thrown by PSYNC once the replica is registered: the connection stops being a normal client and
// goes to the feeder. the I/O layer catches it (via CommandHandler.takeHandOver) and does the move
public final class HandOver extends RuntimeException {
    private final transient ReplicaFeeder feeder;

    public HandOver(ReplicaFeeder feeder) {
        super(null, null, false, false);
        this.feeder = feeder;
    }

    public ReplicaFeeder feeder() {
        return feeder;
    }
}
