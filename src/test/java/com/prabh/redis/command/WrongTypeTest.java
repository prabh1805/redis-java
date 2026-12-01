package com.prabh.redis.command;

import com.prabh.redis.command.generic.DelCommand;
import com.prabh.redis.command.generic.ExistsCommand;
import com.prabh.redis.command.generic.TypeCommand;
import com.prabh.redis.command.hash.HdelCommand;
import com.prabh.redis.command.hash.HgetCommand;
import com.prabh.redis.command.hash.HgetallCommand;
import com.prabh.redis.command.hash.HsetCommand;
import com.prabh.redis.command.list.LlenCommand;
import com.prabh.redis.command.list.LpopCommand;
import com.prabh.redis.command.list.LpushCommand;
import com.prabh.redis.command.list.LrangeCommand;
import com.prabh.redis.command.list.RpopCommand;
import com.prabh.redis.command.list.RpushCommand;
import com.prabh.redis.command.set.SaddCommand;
import com.prabh.redis.command.set.SismemberCommand;
import com.prabh.redis.command.set.SmembersCommand;
import com.prabh.redis.command.set.SremCommand;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.command.zset.ZaddCommand;
import com.prabh.redis.command.zset.ZrangeCommand;
import com.prabh.redis.command.zset.ZrangebyscoreCommand;
import com.prabh.redis.command.zset.ZremCommand;
import com.prabh.redis.command.zset.ZscoreCommand;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

// every type-specific command against a key of every other type: always WRONGTYPE, and the key is left alone
class WrongTypeTest {

    // one valid call per type-specific command, grouped by the type it works on. "k" is the key
    private static final Map<String, List<String[]>> COMMANDS_BY_TYPE = Map.of(
            "string", List.<String[]>of(new String[]{"GET", "k"}),
            "list", List.of(new String[]{"LPUSH", "k", "x"}, new String[]{"RPUSH", "k", "x"}, new String[]{"LPOP", "k"},
                    new String[]{"RPOP", "k", "1"}, new String[]{"LRANGE", "k", "0", "-1"}, new String[]{"LLEN", "k"}),
            "hash", List.of(new String[]{"HSET", "k", "f", "v"}, new String[]{"HGET", "k", "f"},
                    new String[]{"HGETALL", "k"}, new String[]{"HDEL", "k", "f"}),
            "set", List.of(new String[]{"SADD", "k", "x"}, new String[]{"SREM", "k", "x"}, new String[]{"SMEMBERS", "k"},
                    new String[]{"SISMEMBER", "k", "x"}),
            "zset", List.of(new String[]{"ZADD", "k", "1", "x"}, new String[]{"ZSCORE", "k", "x"},
                    new String[]{"ZRANGE", "k", "0", "-1"}, new String[]{"ZRANGEBYSCORE", "k", "-inf", "+inf"},
                    new String[]{"ZREM", "k", "x"}));

    private static final Map<String, String[]> CREATE = Map.of(
            "string", new String[]{"SET", "k", "v"},
            "list", new String[]{"RPUSH", "k", "a"},
            "hash", new String[]{"HSET", "k", "a", "1"},
            "set", new String[]{"SADD", "k", "a"},
            "zset", new String[]{"ZADD", "k", "1", "a"});

    private TestClient client;

    @BeforeEach
    void setUp() {
        client = new TestClient(new SetCommand(), new GetCommand(), new DelCommand(), new ExistsCommand(), new TypeCommand(),
                new LpushCommand(), new RpushCommand(), new LpopCommand(), new RpopCommand(), new LrangeCommand(), new LlenCommand(),
                new HsetCommand(), new HgetCommand(), new HgetallCommand(), new HdelCommand(),
                new SaddCommand(), new SremCommand(), new SmembersCommand(), new SismemberCommand(),
                new ZaddCommand(), new ZscoreCommand(), new ZrangeCommand(), new ZrangebyscoreCommand(), new ZremCommand());
    }

    @Test
    void everyTypeSpecificCommandRejectsEveryOtherType() throws Exception {
        int checked = 0;
        for (String keyType : CREATE.keySet()) {
            for (Map.Entry<String, List<String[]>> group : COMMANDS_BY_TYPE.entrySet()) {
                if (group.getKey().equals(keyType)) {
                    continue;
                }
                for (String[] command : group.getValue()) {
                    client.send("DEL", "k");
                    client.send(CREATE.get(keyType));

                    assertEquals(TestClient.WRONGTYPE, client.send(command), String.join(" ", command) + " on a " + keyType);
                    assertEquals("+" + keyType + "\r\n", client.send("TYPE", "k"), "key changed type after " + command[0]);
                    checked++;
                }
            }
        }
        // 5 key types x the 20 commands that belong to the other 4 types
        assertEquals(80, checked);
    }

    @Test
    void typeAgnosticCommandsWorkOnEveryType() throws Exception {
        for (String keyType : CREATE.keySet()) {
            client.send("DEL", "k");
            client.send(CREATE.get(keyType));
            assertEquals(":1\r\n", client.send("EXISTS", "k"), keyType);
            assertEquals("+OK\r\n", client.send("SET", "k", "replaced"), keyType);
            assertEquals("+string\r\n", client.send("TYPE", "k"), keyType);
            assertEquals(":1\r\n", client.send("DEL", "k"), keyType);
        }
    }
}
