package io.github.nirberko.ambitdb.jdbc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.nirberko.ambitdb.jdbc.wire.Answer;
import io.github.nirberko.ambitdb.jdbc.wire.Client;
import io.github.nirberko.ambitdb.jdbc.wire.Messages.Column;
import io.github.nirberko.ambitdb.jdbc.wire.ProtocolException;
import io.github.nirberko.ambitdb.jdbc.wire.ServerException;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** The driver against a scripted server that sends exactly the bytes in PROTOCOL.md. */
class WireTest {

    /**
     * Bytes from a spec-style listing: hex pairs, and "quoted text" as UTF-8. For example
     * {@code bytes("51 00 00 00 17", "\"reach\"")}.
     */
    static byte[] bytes(String... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String part : parts) {
            for (String token : part.trim().split("\\s+(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)")) {
                if (token.isEmpty()) {
                    continue;
                }
                if (token.startsWith("\"")) {
                    byte[] b = token.substring(1, token.length() - 1).getBytes(StandardCharsets.UTF_8);
                    out.write(b, 0, b.length);
                } else {
                    out.write(Integer.parseInt(token, 16));
                }
            }
        }
        return out.toByteArray();
    }

    // Section 11.1: a 1.1 client with a token, opening the database "acme".
    static final byte[] OPENING = bytes("41 4D 42 54  00 01  00 01");
    static final byte[] HELLO_TOKEN = bytes(
            "48 00 00 00 33", "00 00 00 0E \"ambitdb-py 0.1\"", "00 00 00 05 \"token\"",
            "00 00 00 0C \"ambt_example\"", "00 00 00 04 \"acme\"");
    static final byte[] WELCOME_11 = bytes(
            "57 00 00 00 35", "00 01", "00 00 00 0D \"ambitdb 0.2.0\"",
            "00 00 00 00 00 00 00 0B", "00 00 00 00 00 00 00 0A", "00", "00",
            "00 00 00 04 \"acme\"", "01 00 00 00 03 \"nir\"");
    /** The same client without a token or database name: auth "none", database "". */
    static final byte[] HELLO = bytes(
            "48 00 00 00 22", "00 00 00 0E \"ambitdb-py 0.1\"", "00 00 00 04 \"none\"", "00 00 00 00", "00 00 00 00");

    // Section 11: what a 1.0 server answers, and the query that follows.
    static final byte[] WELCOME = bytes(
            "57 00 00 00 25", "00 00", "00 00 00 0D \"ambitdb 0.2.0\"",
            "00 00 00 00 00 00 00 0B", "00 00 00 00 00 00 00 0A", "00", "00");
    static final byte[] QUERY = bytes("51 00 00 00 17", "00 00 00 01", "00 00 00 0D \"reach from k1\"", "00 00");
    static final byte[] COLUMNS = bytes(
            "43 00 00 00 16", "00 00 00 01", "00 02", "00 00 00 02 \"id\" 01", "00 00 00 04 \"name\" 01");
    static final byte[] ROWS = bytes(
            "52 00 00 00 23", "00 00 00 01", "00 00 00 01", "01 00 00 00 06 \"deploy\"", "01 00 00 00 0B \"Deploy role\"");
    static final byte[] DONE = bytes(
            "44 00 00 00 2C", "00 00 00 01", "00 00 00 00 00 00 00 01",
            "01 00 00 00 13 \"k1 reaches 1 things\"", "3F CA E1 47 AE 14 7A E1");
    static final byte[] TERMINATE = bytes("58 00 00 00 00");

    /** A server that plays a script: read exactly these bytes, then write those. */
    interface Script {
        void play(InputStream in, OutputStream out) throws IOException;
    }

    static CompletableFuture<Void> serve(ServerSocket listener, Script script) {
        return CompletableFuture.runAsync(() -> {
            try (Socket s = listener.accept()) {
                s.setSoTimeout(5000);
                script.play(s.getInputStream(), s.getOutputStream());
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
    }

    static void expect(InputStream in, byte[] expected, String what) throws IOException {
        byte[] got = new byte[expected.length];
        new DataInputStream(in).readFully(got);
        assertArrayEquals(expected, got, what + " differs from PROTOCOL.md section 11");
    }

    @Test
    void theFullExampleByteByByte() throws Exception {
        try (ServerSocket listener = new ServerSocket(0)) {
            CompletableFuture<Void> server = serve(listener, (in, out) -> {
                expect(in, OPENING, "opening bytes");
                expect(in, HELLO_TOKEN, "Hello");
                out.write(WELCOME_11);
                out.flush();
                expect(in, QUERY, "Query");
                out.write(COLUMNS);
                out.write(ROWS);
                out.write(DONE);
                out.flush();
                expect(in, TERMINATE, "Terminate");
            });

            Client c = Client.connect(new Client.Options(
                    "127.0.0.1", listener.getLocalPort(), "ambitdb-py 0.1", "acme", "ambt_example", null, false, 5000, 5000));
            assertEquals(1, c.welcome().minor());
            assertEquals("ambitdb 0.2.0", c.welcome().server());
            assertEquals(11, c.welcome().things());
            assertEquals(10, c.welcome().connections());
            assertNull(c.welcome().rules());
            assertNull(c.welcome().warning());
            assertEquals("acme", c.welcome().database());
            assertEquals("nir", c.welcome().user());

            Answer a = c.query("reach from k1", List.of());
            assertEquals(List.of(new Column("id", 1), new Column("name", 1)), a.columns());
            assertArrayEquals(new Object[] {"deploy", "Deploy role"}, a.nextRow());
            assertNull(a.nextRow());
            assertEquals(1, a.done().rows());
            assertEquals("k1 reaches 1 things", a.done().note());
            assertEquals(0.21, a.done().serverMs(), 1e-12);
            c.close();
            server.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aVersion10ServerStillWorks() throws Exception {
        // Section 11's Welcome has no database or user: a 1.0 server answering a 1.1 client.
        try (ServerSocket listener = new ServerSocket(0)) {
            CompletableFuture<Void> server = serve(listener, (in, out) -> {
                expect(in, OPENING, "opening bytes");
                expect(in, HELLO, "Hello");
                out.write(WELCOME);
                out.flush();
                expect(in, QUERY, "Query");
                out.write(COLUMNS);
                out.write(ROWS);
                out.write(DONE);
                out.flush();
            });
            Client c = Client.connect("127.0.0.1", listener.getLocalPort(), "ambitdb-py 0.1", 5000, 5000);
            assertEquals(0, c.welcome().minor());
            assertNull(c.welcome().database());
            assertNull(c.welcome().user());
            Answer a = c.query("reach from k1", List.of());
            assertArrayEquals(new Object[] {"deploy", "Deploy role"}, a.nextRow());
            server.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void unknownMessagesAndExtraFieldsAreSkipped() throws Exception {
        // Section 9: a newer minor version may add message types and fields at the end.
        byte[] welcomeWithExtra = bytes(
                "57 00 00 00 27", "00 00", "00 00 00 0D \"ambitdb 0.2.0\"",
                "00 00 00 00 00 00 00 0B", "00 00 00 00 00 00 00 0A", "00", "00", "AA BB");
        byte[] unknown = bytes("5A 00 00 00 03 01 02 03");
        try (ServerSocket listener = new ServerSocket(0)) {
            CompletableFuture<Void> server = serve(listener, (in, out) -> {
                expect(in, OPENING, "opening bytes");
                expect(in, HELLO, "Hello");
                out.write(unknown);
                out.write(welcomeWithExtra);
                out.flush();
                expect(in, QUERY, "Query");
                out.write(COLUMNS);
                out.write(unknown);
                out.write(ROWS);
                out.write(DONE);
                out.flush();
            });
            Client c = Client.connect("127.0.0.1", listener.getLocalPort(), "ambitdb-py 0.1", 5000, 5000);
            Answer a = c.query("reach from k1", List.of());
            assertArrayEquals(new Object[] {"deploy", "Deploy role"}, a.nextRow());
            assertNull(a.nextRow());
            server.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void anAnswerForAnotherQueryIsAProtocolError() throws Exception {
        byte[] wrongId = bytes("43 00 00 00 08", "00 00 00 07", "00 00", "00 00");
        try (ServerSocket listener = new ServerSocket(0)) {
            CompletableFuture<Void> server = serve(listener, (in, out) -> {
                expect(in, OPENING, "opening bytes");
                expect(in, HELLO, "Hello");
                out.write(WELCOME);
                out.flush();
                expect(in, QUERY, "Query");
                out.write(wrongId);
                out.flush();
            });
            Client c = Client.connect("127.0.0.1", listener.getLocalPort(), "ambitdb-py 0.1", 5000, 5000);
            assertThrows(ProtocolException.class, () -> c.query("reach from k1", List.of()));
            assertTrue(c.isBroken());
            server.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aRefusedHelloThrowsTheServerError() throws Exception {
        byte[] error = bytes("45 00 00 00 1B", "00 00 00 00", "00 00 00 04 \"auth\"", "00 00 00 0B \"no password\"");
        try (ServerSocket listener = new ServerSocket(0)) {
            CompletableFuture<Void> server = serve(listener, (in, out) -> {
                expect(in, OPENING, "opening bytes");
                expect(in, HELLO, "Hello");
                out.write(error);
                out.flush();
            });
            ServerException e = assertThrows(
                    ServerException.class,
                    () -> Client.connect("127.0.0.1", listener.getLocalPort(), "ambitdb-py 0.1", 5000, 5000));
            assertEquals("auth", e.code());
            assertEquals("no password", e.getMessage());
            assertTrue(e.closesConnection());
            server.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void helloMatchesTheSpec() {
        // Hello bodies alone, without the 5-byte frame header.
        assertArrayEquals(java.util.Arrays.copyOfRange(HELLO_TOKEN, 5, HELLO_TOKEN.length),
                Client.hello("ambitdb-py 0.1", "ambt_example", "acme"));
        assertArrayEquals(java.util.Arrays.copyOfRange(HELLO, 5, HELLO.length), Client.hello("ambitdb-py 0.1", null, ""));
    }
}
