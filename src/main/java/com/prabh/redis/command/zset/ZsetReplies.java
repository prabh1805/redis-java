package com.prabh.redis.command.zset;

import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.ScoredMember;
import com.prabh.redis.util.Numbers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

// ZRANGE and ZRANGEBYSCORE answer the same way: members, or member/score pairs with WITHSCORES
final class ZsetReplies {
    private ZsetReplies() {
    }

    static void writeRange(RespWriter writer, List<ScoredMember> entries, boolean withScores) throws IOException {
        List<byte[]> items = new ArrayList<>(withScores ? entries.size() * 2 : entries.size());
        for (ScoredMember entry : entries) {
            items.add(entry.member());
            if (withScores) {
                items.add(Numbers.formatScore(entry.score()).getBytes(StandardCharsets.US_ASCII));
            }
        }
        writer.writeArray(items);
    }

    static boolean is(byte[] arg, String option) {
        return new String(arg, StandardCharsets.ISO_8859_1).equalsIgnoreCase(option);
    }
}
