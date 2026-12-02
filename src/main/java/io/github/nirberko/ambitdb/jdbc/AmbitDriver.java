package io.github.nirberko.ambitdb.jdbc;

import io.github.nirberko.ambitdb.jdbc.wire.Client;
import io.github.nirberko.ambitdb.jdbc.wire.ServerException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLInvalidAuthorizationSpecException;
import java.sql.SQLNonTransientConnectionException;
import java.util.Properties;
import java.util.logging.Logger;
import javax.net.ssl.SSLException;

/**
 * The AmbitDB JDBC driver. URL: {@code jdbc:ambitdb://localhost:7744/DATABASE}.
 *
 * <p>Connects to {@code ambitdb serve DATA --listen}. Queries are written in the AmbitDB query
 * language ({@code reach from "CI deploy key" at 2026-11-10}), not SQL. A server with users wants
 * a token: give it as the password.
 */
public final class AmbitDriver implements Driver {
    static {
        try {
            DriverManager.registerDriver(new AmbitDriver());
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Name and version sent to the server in Hello, for its log. */
    static final String CLIENT_NAME = "ambitdb-jdbc " + Version.TEXT;

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        if (!acceptsURL(url)) {
            return null; // JDBC: let another driver try
        }
        ConnectionUrl u = ConnectionUrl.parse(url, info);
        Client client;
        try {
            client = open(u, u.database());
        } catch (SQLException e) {
            // No database in the URL and several on the server: start on the first one this user
            // may open. The connection still shows and reaches all of them (see AmbitConnection).
            client = firstOpenable(u, e);
        }

        String user = client.welcome().user();
        if (u.user() != null && user != null && !u.user().equals(user)) {
            try {
                client.close();
            } catch (IOException ignored) {
                // closing after a refusal
            }
            throw new SQLInvalidAuthorizationSpecException(
                    "this token belongs to the user '" + user + "', not '" + u.user() + "'", "28000");
        }
        return new AmbitConnection(client, u);
    }

    /** The server's answer when Hello names no database and it has several (server.rs). */
    private static final java.util.regex.Pattern SEVERAL =
            java.util.regex.Pattern.compile("several databases; choose one of: (.*?)(?:\\. Hint:.*)?$");

    /**
     * Opens the first database listed in a "choose one of" refusal that this user may open, or
     * throws {@code refusal} when it is not one, or none can be opened.
     */
    private static Client firstOpenable(ConnectionUrl u, SQLException refusal) throws SQLException {
        java.util.regex.Matcher m = SEVERAL.matcher(refusal.getMessage() == null ? "" : refusal.getMessage());
        if ((u.database() != null && !u.database().isEmpty()) || !m.find()) {
            throw refusal;
        }
        for (String name : m.group(1).split(",\\s*")) {
            if (name.isBlank()) {
                continue;
            }
            try {
                return open(u, name.trim());
            } catch (SQLInvalidAuthorizationSpecException notAllowed) {
                // this user may not open it; try the next one
            }
        }
        throw refusal;
    }

    /** Opens a session to {@code database} (null or empty: the server's only one) on the URL's server. */
    static Client open(ConnectionUrl u, String database) throws SQLException {
        Client.Options options = new Client.Options(
                u.host(),
                u.port(),
                CLIENT_NAME,
                database,
                u.password(),
                u.tls() ? Tls.context(u.tlsCaFile()) : null,
                u.tlsVerifyHostname(),
                u.connectTimeoutMs(),
                u.socketTimeoutMs());
        try {
            return Client.connect(options);
        } catch (ServerException e) {
            throw explain(e, u);
        } catch (SSLException e) {
            throw new SQLNonTransientConnectionException(
                    "TLS with " + u.host() + ":" + u.port() + " failed: " + e.getMessage()
                            + ". Is the server started with --tls-cert? For a self-signed certificate,"
                            + " set tlsCaFile to its cert.pem.",
                    "08001",
                    e);
        } catch (ConnectException | UnknownHostException | SocketTimeoutException e) {
            throw new SQLNonTransientConnectionException(
                    "cannot reach an AmbitDB server at " + u.host() + ":" + u.port()
                            + " (" + e.getMessage() + "). Is `ambitdb serve DATA --listen` running?",
                    "08001",
                    e);
        } catch (IOException e) {
            if (!u.tls()) {
                // A TLS server drops a plain client only if it cannot answer; most often this is
                // a server that expected TLS and saw something else.
                throw new SQLNonTransientConnectionException(
                        "lost the connection to " + u.host() + ":" + u.port() + " while starting: " + e.getMessage(),
                        "08001",
                        e);
            }
            throw Errors.io(e);
        }
    }

    /** Adds a hint to the errors people meet when setting up a connection. */
    private static SQLException explain(ServerException e, ConnectionUrl u) {
        SQLException sql = Errors.from(e);
        String hint = null;
        String m = e.getMessage();
        if (m.contains("requires TLS")) {
            hint = "add ?tls=true to the URL (and tlsCaFile=PATH for a self-signed certificate)";
        } else if (m.contains("needs a token")) {
            hint = "put the token from `ambitdb user add` in the password field";
        } else if (m.contains("has no users")) {
            hint = "leave the password empty";
        } else if (m.contains("choose one of")) {
            hint = "add the database to the URL: jdbc:ambitdb://" + u.host() + ":" + u.port() + "/NAME";
        }
        if (hint == null) {
            return sql;
        }
        SQLException withHint = sql instanceof SQLInvalidAuthorizationSpecException
                ? new SQLInvalidAuthorizationSpecException(sql.getMessage() + ". Hint: " + hint, sql.getSQLState(), e)
                : new SQLException(sql.getMessage() + ". Hint: " + hint, sql.getSQLState(), e);
        return withHint;
    }

    @Override
    public boolean acceptsURL(String url) {
        return ConnectionUrl.accepts(url);
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
        return new DriverPropertyInfo[] {
            property(ConnectionUrl.DATABASE, "", "The database to start on. Empty: the first one you may open. Every database you may open is reachable."),
            property(ConnectionUrl.USER, "", "Your user name. Optional: the token says who you are; when given, it is checked."),
            property(ConnectionUrl.PASSWORD, "", "Your token, from `ambitdb user add`. Empty for a server without users."),
            property(ConnectionUrl.TLS, "false", "true to connect with TLS. Needed by servers started with --tls-cert."),
            property(ConnectionUrl.TLS_CA_FILE, "", "A PEM certificate to trust, such as cert.pem from `ambitdb tls self-signed`."),
            property(ConnectionUrl.TLS_VERIFY_HOSTNAME, "true", "Check that the certificate names the host connected to."),
            property(ConnectionUrl.CONNECT_TIMEOUT, String.valueOf(ConnectionUrl.DEFAULT_CONNECT_TIMEOUT_MS),
                    "Milliseconds to wait for the server to accept the connection. 0 waits forever."),
            property(ConnectionUrl.SOCKET_TIMEOUT, "0", "Milliseconds to wait for any answer from the server. 0 waits forever."),
        };
    }

    private static DriverPropertyInfo property(String name, String value, String description) {
        DriverPropertyInfo p = new DriverPropertyInfo(name, value);
        p.description = description;
        return p;
    }

    @Override
    public int getMajorVersion() {
        return Version.MAJOR;
    }

    @Override
    public int getMinorVersion() {
        return Version.MINOR;
    }

    /** AmbitDB is not an SQL database, so the driver is not JDBC compliant in the formal sense. */
    @Override
    public boolean jdbcCompliant() {
        return false;
    }

    @Override
    public Logger getParentLogger() {
        return Logger.getLogger("io.github.nirberko.ambitdb.jdbc");
    }
}
