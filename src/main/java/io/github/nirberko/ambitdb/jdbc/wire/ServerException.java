package io.github.nirberko.ambitdb.jdbc.wire;

import java.util.Set;

/** An {@code Error} message from the server (section 7). */
public final class ServerException extends Exception {
    private static final long serialVersionUID = 1L;

    /** Codes after which the server closes the connection (section 7). */
    private static final Set<String> CLOSING = Set.of("too_large", "protocol", "version", "auth");

    private final long queryId;
    private final String code;

    public ServerException(long queryId, String code, String message) {
        super(message);
        this.queryId = queryId;
        this.code = code;
    }

    /** The id of the query that failed, or 0 for an error not tied to a query. */
    public long queryId() {
        return queryId;
    }

    /** The stable error code: syntax, not_found, invalid, too_large, protocol, version, auth, internal, ... */
    public String code() {
        return code;
    }

    /** Whether the server closes the connection after this error. */
    public boolean closesConnection() {
        return CLOSING.contains(code);
    }
}
