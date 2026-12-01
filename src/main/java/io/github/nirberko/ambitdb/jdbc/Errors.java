package io.github.nirberko.ambitdb.jdbc;

import io.github.nirberko.ambitdb.jdbc.wire.ServerException;
import java.io.IOException;
import java.sql.SQLDataException;
import java.sql.SQLException;
import java.sql.SQLInvalidAuthorizationSpecException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLSyntaxErrorException;

/** Turns protocol errors into the {@link SQLException}s JDBC tools expect. */
final class Errors {
    private Errors() {}

    /**
     * Maps a server error code (protocol section 7) to an SQLException with a standard SQLState.
     * The AmbitDB code is kept as the start of the message, so it can be read by people and
     * programs alike: {@code [not_found] no thing has the id or name 'x'}.
     */
    static SQLException from(ServerException e) {
        String message = "[" + e.code() + "] " + e.getMessage();
        switch (e.code()) {
            case "syntax":
                return new SQLSyntaxErrorException(message, "42000", e);
            case "not_found":
                return new SQLException(message, "42704", e);
            case "invalid":
                return new SQLDataException(message, "22023", e);
            case "too_large":
                return new SQLNonTransientConnectionException(message, "54000", e);
            case "protocol":
                return new SQLNonTransientConnectionException(message, "08P01", e);
            case "version":
                return new SQLNonTransientConnectionException(message, "08001", e);
            case "auth":
                return new SQLInvalidAuthorizationSpecException(message, "28000", e);
            default: // "internal", and any code added in a later minor version (section 7)
                return new SQLException(message, "XX000", e);
        }
    }

    /** A network failure: the connection is gone. */
    static SQLException io(IOException e) {
        return new SQLNonTransientConnectionException("lost the connection to AmbitDB: " + e.getMessage(), "08006", e);
    }

    static SQLException closed(String what) {
        return new SQLException(what + " is closed", "08003");
    }
}
