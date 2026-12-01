package io.github.nirberko.ambitdb.jdbc.wire;

import java.io.IOException;

/** The server sent bytes that do not follow the protocol. The connection cannot be trusted after it. */
public final class ProtocolException extends IOException {
    private static final long serialVersionUID = 1L;

    public ProtocolException(String message) {
        super("protocol error: " + message);
    }
}
