package io.github.nirberko.ambitdb.jdbc.wire;

import io.github.nirberko.ambitdb.jdbc.wire.Messages.Frame;
import io.github.nirberko.ambitdb.jdbc.wire.Messages.Welcome;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * One connection to an AmbitDB server, speaking protocol version 1.1. Knows nothing about JDBC, so
 * it can also be used as a small Java client on its own.
 *
 * <p>Not thread-safe: use it from one thread at a time.
 */
public final class Client implements Closeable {
    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    private Welcome welcome;
    private final List<String> notices = new ArrayList<>();
    private long nextId = 1;
    private boolean broken;

    private Client(Socket socket) throws IOException {
        this.socket = socket;
        this.in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 1 << 16));
        this.out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 1 << 16));
    }

    /**
     * How to connect.
     *
     * @param clientName driver name and version, for the server's log
     * @param database the database to open; empty for the server's only one
     * @param token the user's token, or {@code null} when the server has no users
     * @param tls TLS settings, or {@code null} for a plain connection
     * @param connectTimeoutMs how long to wait for the connection; 0 waits forever
     * @param readTimeoutMs how long to wait for any answer; 0 waits forever
     */
    public record Options(
            String host, int port, String clientName, String database, String token, SSLContext tls,
            boolean verifyHostname, int connectTimeoutMs, int readTimeoutMs) {}

    /** Connects without TLS, a token or a database name, as a protocol 1.0 client would. */
    public static Client connect(String host, int port, String clientName, int connectTimeoutMs, int readTimeoutMs)
            throws IOException, ServerException {
        return connect(new Options(host, port, clientName, "", null, null, false, connectTimeoutMs, readTimeoutMs));
    }

    /** Connects, starts TLS if asked, and starts a session (sections 1 and 4). */
    public static Client connect(Options o) throws IOException, ServerException {
        Socket s = new Socket();
        Socket used = s;
        try {
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(o.host(), o.port()), o.connectTimeoutMs());
            s.setSoTimeout(o.readTimeoutMs());
            if (o.tls() != null) {
                // TLS starts right after connecting, before the opening bytes (section 1).
                SSLSocket ssl = (SSLSocket) o.tls().getSocketFactory().createSocket(s, o.host(), o.port(), true);
                used = ssl;
                SSLParameters params = ssl.getSSLParameters();
                if (o.verifyHostname()) {
                    params.setEndpointIdentificationAlgorithm("HTTPS");
                }
                ssl.setSSLParameters(params);
                ssl.startHandshake();
            }
            Client c = new Client(used);
            c.welcome = c.handshake(o.clientName(), o.token(), o.database());
            return c;
        } catch (IOException | ServerException | RuntimeException e) {
            used.close();
            s.close();
            throw e;
        }
    }

    /** The server's Welcome. */
    public Welcome welcome() {
        return welcome;
    }

    /** Notices received outside an answer, oldest first; reading them clears the list. */
    public List<String> takeNotices() {
        List<String> copy = new ArrayList<>(notices);
        notices.clear();
        return copy;
    }

    /** How long to wait for any message from the server, in milliseconds; 0 waits forever. */
    public void setTimeout(int ms) throws SocketException {
        socket.setSoTimeout(ms);
    }

    /** Whether the connection can no longer be used. */
    public boolean isBroken() {
        return broken || socket.isClosed();
    }

    /** Sends a query and returns its answer, whose first message has already been read. */
    public Answer query(String text, List<String> params) throws IOException, ServerException {
        byte[] t = text.getBytes(StandardCharsets.UTF_8);
        if (t.length > Protocol.MAX_QUERY_TEXT) {
            throw new IllegalArgumentException("the query is longer than 64 KiB");
        }
        if (params.size() > 0xffff) {
            throw new IllegalArgumentException("too many parameters");
        }
        long id = nextId;
        nextId = nextId == 0xffffffffL ? 1 : nextId + 1;
        BodyWriter w = new BodyWriter().u32(id).str(text).u16(params.size());
        for (String p : params) {
            w.str(p);
        }
        send(Protocol.QUERY, w.bytes());
        return Answer.start(this, id);
    }

    /** Checks that the connection works (section 8). */
    public void ping() throws IOException, ServerException {
        long token = System.nanoTime();
        send(Protocol.PING, new BodyWriter().u64(token).bytes());
        while (true) {
            Frame f = read();
            if (f.type() == Protocol.PONG) {
                if (new BodyReader(f.body()).u64() != token) {
                    throw fail("a Pong carries the wrong token");
                }
                return;
            }
            if (f.type() == Protocol.ERROR) {
                throw serverError(f.body());
            }
            // Any other known message here is out of place; unknown ones are skipped (section 9).
            if (isKnown(f.type())) {
                throw fail("unexpected message '" + (char) f.type() + "' while waiting for Pong");
            }
        }
    }

    /** Ends the session politely (Terminate, section 8) and closes the socket. */
    @Override
    public void close() throws IOException {
        if (socket.isClosed()) {
            return;
        }
        try {
            if (!broken) {
                send(Protocol.TERMINATE, new byte[0]);
            }
        } catch (IOException ignored) {
            // The server may already be gone; closing is all that is left to do.
        } finally {
            broken = true;
            socket.close();
        }
    }

    // ------------------------------------------------------------------ framing

    void send(byte type, byte[] body) throws IOException {
        if (broken) {
            throw new SocketException("the connection is closed");
        }
        if (body.length > Protocol.MAX_CLIENT_MESSAGE) {
            throw new IllegalArgumentException("a message is larger than 1 MiB");
        }
        try {
            out.writeByte(type);
            out.writeInt(body.length);
            out.write(body);
            out.flush();
        } catch (IOException e) {
            broken = true;
            throw e;
        }
    }

    /** Reads the next message. Notices are collected, not returned. */
    Frame read() throws IOException {
        while (true) {
            Frame f = readFrame();
            if (f.type() == Protocol.NOTICE) {
                notices.add(new BodyReader(f.body()).str());
                continue;
            }
            return f;
        }
    }

    private Frame readFrame() throws IOException {
        try {
            int type = in.read();
            if (type < 0) {
                throw new EOFException("the server closed the connection");
            }
            long length = in.readInt() & 0xffffffffL;
            if (length > Protocol.MAX_SERVER_MESSAGE) {
                throw fail("a message of " + length + " bytes is larger than the 64 MiB limit");
            }
            byte[] body = new byte[(int) length];
            in.readFully(body);
            return new Frame((byte) type, body);
        } catch (IOException e) {
            broken = true;
            throw e;
        }
    }

    ProtocolException fail(String message) {
        broken = true;
        return new ProtocolException(message);
    }

    ServerException serverError(byte[] body) throws ProtocolException {
        ServerException e = Messages.error(body);
        if (e.closesConnection()) {
            broken = true;
        }
        return e;
    }

    static boolean isKnown(byte type) {
        switch (type) {
            case Protocol.WELCOME:
            case Protocol.COLUMNS:
            case Protocol.ROWS:
            case Protocol.DONE:
            case Protocol.ERROR:
            case Protocol.NOTICE:
            case Protocol.PONG:
                return true;
            default:
                return false;
        }
    }

    private Welcome handshake(String clientName, String token, String database) throws IOException, ServerException {
        out.write(Protocol.MAGIC);
        out.writeShort(Protocol.MAJOR);
        out.writeShort(Protocol.MINOR);
        send(Protocol.HELLO, hello(clientName, token, database));
        while (true) {
            Frame f = read();
            if (f.type() == Protocol.WELCOME) {
                return Welcome.read(f.body());
            }
            if (f.type() == Protocol.ERROR) {
                throw serverError(f.body());
            }
            if (isKnown(f.type())) {
                throw fail("unexpected message '" + (char) f.type() + "' instead of Welcome");
            }
        }
    }

    /**
     * The Hello body (section 4.2): {@code "token"} with the token when there is one, else
     * {@code "none"}, then the database name (protocol 1.1). Public so tests can compare it with
     * the spec's examples.
     */
    public static byte[] hello(String clientName, String token, String database) {
        boolean hasToken = token != null && !token.isEmpty();
        return new BodyWriter()
                .str(clientName)
                .str(hasToken ? "token" : "none")
                .str(hasToken ? token : "")
                .str(database == null ? "" : database)
                .bytes();
    }
}
