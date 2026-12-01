package com.prabh.redis.command;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class CommandRegistry {

    private final Map<String, Command> byName = new HashMap<>();

    public CommandRegistry(List<Command> commands) {
        for (Command command : commands) {
            if(byName.containsKey(command.name())){
                throw new IllegalArgumentException("Command with name " + command.name() + " already exists");
            }
            byName.put(command.name(), command);
        }
    }

    public Command get(String name) {
        return byName.get(name);
    }
}