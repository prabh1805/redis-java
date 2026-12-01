package com.prabh.redis.command.server;

import com.prabh.redis.command.Command;
import com.prabh.redis.persistence.SnapshotSaver;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;

import java.io.IOException;
import java.util.List;

// SAVE: snapshot with everyone waiting, disk write included - same as redis's SAVE
public class SaveCommand implements Command {

    private final SnapshotSaver saver;

    public SaveCommand(SnapshotSaver saver) {
        this.saver = saver;
    }

    @Override
    public String name() {
        return "save";
    }

    @Override
    public int arity() {
        return 1;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        saver.save();
        writer.writeSimpleString("OK");
    }
}
