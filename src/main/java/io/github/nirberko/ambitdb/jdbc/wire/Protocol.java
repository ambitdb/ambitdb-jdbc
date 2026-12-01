package io.github.nirberko.ambitdb.jdbc.wire;

import java.nio.charset.StandardCharsets;

/**
 * Constants of the AmbitDB wire protocol, version 1 (AmbitDB's {@code docs/PROTOCOL.md}).
 * Section numbers below refer to that document.
 */
public final class Protocol {
    private Protocol() {}

    /** The 4 bytes a client sends first (section 4.1). */
    public static final byte[] MAGIC = "AMBT".getBytes(StandardCharsets.US_ASCII);
    public static final int MAJOR = 1;
    /** 1.1 added TLS, tokens and named databases. */
    public static final int MINOR = 1;
    public static final int DEFAULT_PORT = 7744;

    // Client to server (section 2).
    public static final byte HELLO = 'H';
    public static final byte QUERY = 'Q';
    public static final byte PING = 'P';
    public static final byte TERMINATE = 'X';

    // Server to client (section 2).
    public static final byte WELCOME = 'W';
    public static final byte COLUMNS = 'C';
    public static final byte ROWS = 'R';
    public static final byte DONE = 'D';
    public static final byte ERROR = 'E';
    public static final byte NOTICE = 'N';
    public static final byte PONG = 'O';

    // Column kinds (section 5.2) and value tags (section 6).
    public static final int KIND_TEXT = 1;
    public static final int KIND_INT = 2;
    public static final int KIND_DATE = 3;
    public static final int TAG_NULL = 0;

    /** Largest message the client may send (section 10). */
    public static final int MAX_CLIENT_MESSAGE = 1 << 20;
    /** Largest query text (section 10). */
    public static final int MAX_QUERY_TEXT = 64 << 10;
    /** Largest message a client must accept from a server (section 10). */
    public static final int MAX_SERVER_MESSAGE = 64 << 20;
}
