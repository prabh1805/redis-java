package com.prabh.redis.replication;

// thrown by PSYNC so the io layer hands the connection to the feeder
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
