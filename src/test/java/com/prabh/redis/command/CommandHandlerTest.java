package com.prabh.redis.command;

import com.prabh.redis.command.connection.EchoCommand;
import com.prabh.redis.command.connection.PingCommand;
import com.prabh.redis.command.generic.DelCommand;
import com.prabh.redis.command.generic.ExistsCommand;
import com.prabh.redis.command.string.GetCommand;
import com.prabh.redis.command.string.SetCommand;
import com.prabh.redis.protocol.RespWriter;
import com.prabh.redis.store.Keyspace;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The dispatcher: name lookup, arity, unknown commands. Plus the phase-1 behaviour of each
 * command, end to end through the handler. Per-command details live in the command's own test.
 */
class CommandHandlerTest {

    /** Stand-in command that records whether it ran, so arity checks can be seen to stop execution. */
    private static class Recording implements Command {
        private final String name;
        private final int arity;
        int executions;

        Recording(String name, int arity) {
            this.name = name;
            this.arity = arity;
        }

        public String name() {
            return name;
        }

        public int arity() {
            return arity;
        }

        public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) throws java.io.IOException {
            executions++;
            writer.writeSimpleString("RAN");
        }
    }

    private ByteArrayOutputStream out;
    private CommandHandler handler;
    private Recording exactlyThree;
    private Recording atLeastThree;

    @BeforeEach
    void setUp() {
        out = new ByteArrayOutputStream();
        exactlyThree = new Recording("exact", 3);
        atLeastThree = new Recording("atleast", -3);
        CommandRegistry commandRegistry = new CommandRegistry(List.of(
                new PingCommand(), new EchoCommand(),
                new DelCommand(), new ExistsCommand(),
                new GetCommand(), new SetCommand(),
                exactlyThree, atLeastThree));
        handler = new CommandHandler(new RespWriter(out), new Keyspace(), commandRegistry);
    }

    private byte[] runBytes(byte[]... args) throws Exception {
        out.reset();
        handler.handle(new ArrayList<>(Arrays.asList(args)));
        return out.toByteArray();
    }

    private String run(String... args) throws Exception {
        byte[][] command = new byte[args.length][];
        for (int i = 0; i < args.length; i++) {
            command[i] = args[i].getBytes(StandardCharsets.UTF_8);
        }
        return new String(runBytes(command), StandardCharsets.ISO_8859_1);
    }

    private static String arityError(String command) {
        return "-ERR wrong number of arguments for '" + command + "' command\r\n";
    }

    // ---- dispatch and arity -------------------------------------------------------------

    @Test
    void positiveArityAcceptsExactlyThatManyIncludingTheName() throws Exception {
        assertEquals("+RAN\r\n", run("exact", "a", "b"));
        assertEquals(1, exactlyThree.executions);
    }

    @Test
    void positiveArityRejectsOneBelowWithoutExecuting() throws Exception {
        assertEquals(arityError("exact"), run("exact", "a"));
        assertEquals(0, exactlyThree.executions);
    }

    @Test
    void positiveArityRejectsOneAboveWithoutExecuting() throws Exception {
        assertEquals(arityError("exact"), run("exact", "a", "b", "c"));
        assertEquals(0, exactlyThree.executions);
    }

    @Test
    void negativeArityAcceptsTheMinimumAndAnyMore() throws Exception {
        assertEquals("+RAN\r\n", run("atleast", "a", "b"));
        assertEquals("+RAN\r\n", run("atleast", "a", "b", "c", "d", "e"));
        assertEquals(2, atLeastThree.executions);
    }

    @Test
    void negativeArityRejectsOneBelowTheMinimumWithoutExecuting() throws Exception {
        assertEquals(arityError("atleast"), run("atleast", "a"));
        assertEquals(0, atLeastThree.executions);
    }

    @Test
    void arityErrorNamesTheCommandInLowercaseWhateverTheClientSent() throws Exception {
        assertEquals(arityError("exact"), run("ExAcT"));
        assertEquals(arityError("get"), run("GET"));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
            // each registered command one argument below and one above its Redis arity
            "ECHO          | echo",
            "ECHO a b      | echo",
            "PING a b      | ping",
            "GET           | get",
            "GET a b       | get",
            "SET k         | set",
            "DEL           | del",
            "EXISTS        | exists",
    })
    void everyCommandRejectsArgumentCountsOutsideItsArity(String line, String lowercaseName) throws Exception {
        assertEquals(arityError(lowercaseName), run(line.split(" ")));
    }

    @Test
    void commandNamesAreCaseInsensitive() throws Exception {
        assertEquals("+PONG\r\n", run("ping"));
        assertEquals("+PONG\r\n", run("PiNg"));
    }

    @Test
    void commandNamesAreMatchedUnderATurkishDefaultLocale() throws Exception {
        Locale original = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        try {
            assertEquals("+PONG\r\n", run("PING"));
            assertEquals(":0\r\n", run("EXISTS", "missing"));
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    void emptyCommandProducesNoReply() throws Exception {
        assertEquals("", run());
    }

    // ---- unknown commands: every expected string below was captured from real Redis -------

    @Test
    void unknownCommandWithoutArgumentsQuotesTheNameAsSent() throws Exception {
        assertEquals("-ERR unknown command 'NoSuch'\r\n", run("NoSuch"));
    }

    @Test
    void unknownCommandWithArgumentsQuotesThem() throws Exception {
        assertEquals("-ERR unknown command 'NoSuch', with args beginning with: 'a' 'b' \r\n",
                run("NoSuch", "a", "b"));
    }

    @Test
    void unknownCommandNameIsCutTo128Bytes() throws Exception {
        assertEquals("-ERR unknown command '" + "x".repeat(128) + "'\r\n", run("x".repeat(200)));
    }

    @Test
    void unknownCommandArgumentsShareA128ByteBudget() throws Exception {
        assertEquals("-ERR unknown command 'nosuch', with args beginning with: '"
                        + "a".repeat(100) + "' '" + "b".repeat(25) + "' \r\n",
                run("nosuch", "a".repeat(100), "b".repeat(100), "c"));
    }

    @Test
    void unknownCommandStopsQuotingOnceTheBudgetIsSpent() throws Exception {
        assertEquals("-ERR unknown command 'nosuch', with args beginning with: '" + "a".repeat(127) + "' \r\n",
                run("nosuch", "a".repeat(127), "b"));
        assertEquals("-ERR unknown command 'nosuch', with args beginning with: '" + "a".repeat(128) + "' \r\n",
                run("nosuch", "a".repeat(128), "b"));
    }

    @Test
    void unknownCommandReplacesCrAndLfWithSpaces() throws Exception {
        assertEquals("-ERR unknown command 'no  such', with args beginning with: 'x y' \r\n",
                run("no\r\nsuch", "x\ny"));
    }

    @Test
    void unknownCommandQuotesBinaryBytesAndStopsAtNul() throws Exception {
        byte[] reply = runBytes("nosuch".getBytes(), new byte[]{(byte) 0xFF, 0x00, 'z'});

        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        expected.writeBytes("-ERR unknown command 'nosuch', with args beginning with: '".getBytes());
        expected.write(0xFF);
        expected.writeBytes("' \r\n".getBytes());
        assertArrayEquals(expected.toByteArray(), reply);
    }

    @Test
    void unknownEmptyCommandName() throws Exception {
        assertEquals("-ERR unknown command ''\r\n", run(""));
    }

    @Test
    void aWrongTypeFromACommandBecomesRedisWrongTypeError() throws Exception {
        Recording wrongType = new Recording("wt", 1) {
            @Override
            public void execute(List<byte[]> args, Keyspace keyspace, RespWriter writer) {
                throw new com.prabh.redis.store.WrongTypeException();
            }
        };
        CommandHandler h = new CommandHandler(new RespWriter(out), new Keyspace(), new CommandRegistry(List.of(wrongType)));

        out.reset();
        h.handle(List.of("wt".getBytes()));

        assertEquals("-WRONGTYPE Operation against a key holding the wrong kind of value\r\n", out.toString());
    }

    // ---- phase-1 behaviour, end to end ----------------------------------------------------

    @Test
    void pingRepliesPong() throws Exception {
        assertEquals("+PONG\r\n", run("PING"));
    }

    @Test
    void pingWithAnArgumentRepliesWithThatArgument() throws Exception {
        assertEquals("$5\r\nhello\r\n", run("PING", "hello"));
    }

    @Test
    void echoRepliesWithItsArgument() throws Exception {
        assertEquals("$5\r\nhello\r\n", run("ECHO", "hello"));
    }

    @Test
    void setThenGetReturnsTheValue() throws Exception {
        assertEquals("+OK\r\n", run("SET", "foo", "bar"));
        assertEquals("$3\r\nbar\r\n", run("GET", "foo"));
    }

    @Test
    void setOverwritesAnExistingValue() throws Exception {
        run("SET", "foo", "old");
        run("SET", "foo", "new");

        assertEquals("$3\r\nnew\r\n", run("GET", "foo"));
    }

    @Test
    void getOnAMissingKeyReturnsNil() throws Exception {
        assertEquals("$-1\r\n", run("GET", "missing"));
    }

    @Test
    void setWithUnknownExtraArgumentsIsASyntaxErrorAndStoresNothing() throws Exception {
        assertEquals("-ERR syntax error\r\n", run("SET", "k", "v", "x"));
        assertEquals("$-1\r\n", run("GET", "k"));
    }

    @Test
    void existsCountsThePresentKeys() throws Exception {
        run("SET", "a", "1");
        run("SET", "b", "2");

        assertEquals(":2\r\n", run("EXISTS", "a", "b", "c"));
        assertEquals(":3\r\n", run("EXISTS", "a", "a", "a"));
    }

    @Test
    void delCountsTheRemovedKeysAndRemovesThem() throws Exception {
        run("SET", "a", "1");
        run("SET", "b", "2");

        assertEquals(":2\r\n", run("DEL", "a", "b", "c"));
        assertEquals("$-1\r\n", run("GET", "a"));
        assertEquals(":0\r\n", run("DEL", "a"));
    }
}
