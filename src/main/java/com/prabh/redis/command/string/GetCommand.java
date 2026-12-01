package com.prabh.redis.command.string;

import com.prabh.redis.command.Command;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Key;
import com.prabh.redis.store.Keyspace;
import com.prabh.redis.store.StringValue;
import com.prabh.redis.store.Value;

import java.io.IOException;
import java.util.List;

public class GetCommand implements Command {
    @Override
    public String name() {
        return "get";
    }

    @Override
    public int arity() {
        return 2;
    }

    @Override
    public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws IOException {
        Value value = keyspace.get(new Key(args.get(1)));
        if(value == null){
            writer.writeNull();
        }else if(value instanceof StringValue sv){
            writer.writeBulkString(sv.bytes());
        }else{
            writer.writeError("WRONGTYPE Operation against a key holding the wrong kind of value");
        }
    }
}
