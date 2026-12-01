package com.prabh.redis.command.server;

import com.prabh.redis.command.Command;
import com.prabh.redis.persistence.AofRewriter;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;

import java.io.IOException;
import java.util.List;

public class BgrewriteaofCommand implements Command {

    private final AofRewriter rewriter;

    public BgrewriteaofCommand(AofRewriter rewriter) {
        this.rewriter = rewriter;
    }

    @Override
    public String name() {
        return "bgrewriteaof";
    }

    @Override
    public int arity() {
        return 1;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        if (!rewriter.start()) {
            writer.writeError("ERR Background append only file rewriting already in progress");
            return;
        }
        writer.writeSimpleString("Background append only file rewriting started");
    }
}
