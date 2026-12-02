package io.github.nirberko.ambitdb.jdbc;

import io.github.nirberko.ambitdb.jdbc.wire.Answer;
import io.github.nirberko.ambitdb.jdbc.wire.Client;
import io.github.nirberko.ambitdb.jdbc.wire.Messages.Welcome;
import io.github.nirberko.ambitdb.jdbc.wire.ServerException;
import java.io.IOException;
import java.net.SocketException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLClientInfoException;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executor;

/**
 * One connection to an AmbitDB server, and through it to every database the user may open.
 *
 * <p>The protocol ties a session to one database, so the connection keeps one session per
 * database it has used: the one it started on, and one more for each database chosen with
 * {@link #setCatalog} or read by the database tree. {@link #getCatalog} is the database queries
 * run on.
 *
 * <p>AmbitDB is read-only over the network and has no transactions: auto-commit is always on,
 * {@code commit} and {@code rollback} do nothing, and the isolation level is "none".
 *
 * <p>One answer is read at a time. Starting a new query while a result set is still open reads
 * and drops the rest of that result set first, and closes it.
 */
public final class AmbitConnection extends BaseConnection {
    /** The session queries run on: the database {@link #getCatalog} names. */
    private Client client;
    /** Every open session, by database name ("" for a 1.0 server, which has no names). */
    private final Map<String, Client> sessions = new java.util.LinkedHashMap<>();
    /** The result set still reading from each session, if any. */
    private final Map<Client, AmbitResultSet> open = new java.util.IdentityHashMap<>();
    /** The session of the last query sent, for {@link #opened}. */
    private Client lastRun;
    private final ConnectionUrl url;
    private final Properties clientInfo = new Properties();
    private SQLWarning warnings;
    private boolean closed;
    private int networkTimeoutMs;

    AmbitConnection(Client client, ConnectionUrl url) {
        this.client = client;
        this.url = url;
        this.networkTimeoutMs = url.socketTimeoutMs();
        sessions.put(nameOf(client), client);
        Welcome w = client.welcome();
        if (w.warning() != null) {
            addWarning("server: " + w.warning());
        }
    }

    private static String nameOf(Client c) {
        String db = c.welcome().database();
        return db == null ? "" : db;
    }

    // ------------------------------------------------------------------ running queries

    /** Sends one query line on the current database and returns its answer. */
    synchronized Answer run(String line, List<String> params) throws SQLException {
        return run(null, line, params);
    }

    /**
     * Sends one query line on {@code database} (null: the current one) and returns its answer,
     * after closing any result set still reading from that database's session.
     */
    synchronized Answer run(String database, String line, List<String> params) throws SQLException {
        checkOpen();
        Client c = session(database);
        AmbitResultSet previous = open.remove(c);
        if (previous != null) {
            previous.closeFromConnection();
        }
        lastRun = c;
        try {
            Answer a = c.query(line, params);
            takeNotices();
            return a;
        } catch (ServerException e) {
            takeNotices();
            throw Errors.from(e);
        } catch (IOException e) {
            throw Errors.io(e);
        }
    }

    /**
     * Runs a query for the driver itself (such as {@code stats} for the database tree) on
     * {@code database} (null: the current one) and reads every row at once.
     */
    synchronized List<Object[]> fetchAll(String database, String line) throws SQLException {
        Answer a = run(database, line, List.of());
        List<Object[]> rows = new java.util.ArrayList<>();
        try {
            for (Object[] row = a.nextRow(); row != null; row = a.nextRow()) {
                rows.add(row);
            }
        } catch (ServerException e) {
            throw Errors.from(e);
        } catch (IOException e) {
            throw Errors.io(e);
        }
        takeNotices();
        return rows;
    }

    synchronized List<Object[]> fetchAll(String line) throws SQLException {
        return fetchAll(null, line);
    }

    /** Records the result set that is now reading from the session of the last query. */
    synchronized void opened(AmbitResultSet rs) {
        if (lastRun != null) {
            open.put(lastRun, rs);
        }
    }

    synchronized void finished(AmbitResultSet rs) {
        open.values().removeIf(r -> r == rs);
        takeNotices();
    }

    /**
     * The session for {@code database}: the current one for null or the current name, an open
     * one, or a new one. A session the server dropped is opened again.
     */
    private Client session(String database) throws SQLException {
        if (database == null || database.equals(nameOf(client))) {
            return client;
        }
        Client c = sessions.get(database);
        if (c != null && c.isBroken()) {
            sessions.remove(database);
            open.remove(c);
            c = null;
        }
        if (c == null) {
            c = AmbitDriver.open(url, database);
            if (networkTimeoutMs > 0) {
                try {
                    c.setTimeout(networkTimeoutMs);
                } catch (SocketException e) {
                    throw Errors.io(e);
                }
            }
            sessions.put(database, c);
        }
        return c;
    }

    /**
     * The databases this user may open, from the server's {@code databases} command. A 1.0
     * server has no such command and only the database of this connection.
     */
    synchronized List<String> databases() throws SQLException {
        if (client.welcome().minor() < 1) {
            return client.welcome().database() == null ? List.of() : List.of(client.welcome().database());
        }
        List<String> names = new java.util.ArrayList<>();
        for (Object[] row : fetchAll("databases")) {
            names.add((String) row[0]);
        }
        return names;
    }

    /** Server notices (such as "the database was reloaded") become connection warnings. */
    private void takeNotices() {
        for (Client c : sessions.values()) {
            for (String n : c.takeNotices()) {
                addWarning("server: " + n);
            }
        }
    }

    synchronized void addWarning(String message) {
        SQLWarning w = new SQLWarning(message, "01000");
        if (warnings == null) {
            warnings = w;
        } else {
            warnings.setNextWarning(w);
        }
    }

    /** The Welcome of the current database's session. */
    synchronized Welcome welcome() {
        return client.welcome();
    }

    ConnectionUrl url() {
        return url;
    }

    private void checkOpen() throws SQLException {
        if (closed || client.isBroken()) {
            throw Errors.closed("the connection");
        }
    }

    // ------------------------------------------------------------------ statements

    @Override
    public Statement createStatement() throws SQLException {
        checkOpen();
        return new AmbitStatement(this);
    }

    @Override
    public Statement createStatement(int resultSetType, int resultSetConcurrency) throws SQLException {
        return createStatement(resultSetType, resultSetConcurrency, ResultSet.CLOSE_CURSORS_AT_COMMIT);
    }

    @Override
    public Statement createStatement(int resultSetType, int resultSetConcurrency, int resultSetHoldability)
            throws SQLException {
        checkKinds(resultSetType, resultSetConcurrency);
        return createStatement();
    }

    @Override
    public PreparedStatement prepareStatement(String sql) throws SQLException {
        checkOpen();
        return new AmbitPreparedStatement(this, sql);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int resultSetType, int resultSetConcurrency)
            throws SQLException {
        checkKinds(resultSetType, resultSetConcurrency);
        return prepareStatement(sql);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int resultSetType, int resultSetConcurrency, int holdability)
            throws SQLException {
        checkKinds(resultSetType, resultSetConcurrency);
        return prepareStatement(sql);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int autoGeneratedKeys) throws SQLException {
        return prepareStatement(sql);
    }

    /**
     * Only forward-only, read-only result sets exist. JDBC lets a driver give the nearest kind
     * with a warning instead of failing, which keeps tools that ask for more working.
     */
    private void checkKinds(int type, int concurrency) {
        if (type != ResultSet.TYPE_FORWARD_ONLY) {
            addWarning("AmbitDB result sets are forward-only; the requested scrollable type was not used");
        }
        if (concurrency != ResultSet.CONCUR_READ_ONLY) {
            addWarning("AmbitDB result sets are read-only; the requested updatable kind was not used");
        }
    }

    @Override
    public String nativeSQL(String sql) {
        return sql;
    }

    // ------------------------------------------------------------------ no transactions

    @Override
    public void setAutoCommit(boolean autoCommit) {
        if (!autoCommit) {
            addWarning("AmbitDB has no transactions; auto-commit stays on");
        }
    }

    @Override
    public boolean getAutoCommit() {
        return true;
    }

    @Override
    public void commit() {
        // Nothing to commit: the server is read-only.
    }

    @Override
    public void rollback() {
        // Nothing to roll back: the server is read-only.
    }

    @Override
    public void setReadOnly(boolean readOnly) {
        // Always read-only.
    }

    @Override
    public boolean isReadOnly() {
        return true;
    }

    @Override
    public void setTransactionIsolation(int level) {
        // There are no transactions to isolate.
    }

    @Override
    public int getTransactionIsolation() {
        return Connection.TRANSACTION_NONE;
    }

    @Override
    public void setHoldability(int holdability) {
        // Result sets end when they are closed; there is nothing to hold over a commit.
    }

    @Override
    public int getHoldability() {
        return ResultSet.CLOSE_CURSORS_AT_COMMIT;
    }

    // ------------------------------------------------------------------ catalogs and settings

    /**
     * Makes {@code catalog} the database later queries run on, opening a session to it the first
     * time. Result sets already open keep reading from their own database.
     */
    @Override
    public synchronized void setCatalog(String catalog) throws SQLException {
        checkOpen();
        if (catalog == null || catalog.isEmpty()) {
            return;
        }
        if (client.welcome().minor() < 1) {
            addWarning("this server (protocol 1.0) serves one database; the connection stays on it");
            return;
        }
        client = session(catalog);
    }

    /** The database queries run on (protocol 1.1), or {@code null} from a 1.0 server. */
    @Override
    public synchronized String getCatalog() {
        return client.welcome().database();
    }

    @Override
    public void setSchema(String schema) {
        // No schemas.
    }

    @Override
    public String getSchema() {
        return null;
    }

    @Override
    public Map<String, Class<?>> getTypeMap() {
        return new HashMap<>();
    }

    @Override
    public void setTypeMap(Map<String, Class<?>> map) throws SQLException {
        if (map != null && !map.isEmpty()) {
            throw new SQLFeatureNotSupportedException("AmbitDB has no user-defined types to map");
        }
    }

    @Override
    public void setClientInfo(String name, String value) {
        clientInfo.setProperty(name, value == null ? "" : value);
    }

    @Override
    public void setClientInfo(Properties properties) throws SQLClientInfoException {
        clientInfo.clear();
        if (properties != null) {
            clientInfo.putAll(properties);
        }
    }

    @Override
    public String getClientInfo(String name) {
        return clientInfo.getProperty(name);
    }

    @Override
    public Properties getClientInfo() {
        Properties copy = new Properties();
        copy.putAll(clientInfo);
        return copy;
    }

    @Override
    public DatabaseMetaData getMetaData() throws SQLException {
        checkOpen();
        return new AmbitDatabaseMetaData(this);
    }

    @Override
    public synchronized SQLWarning getWarnings() throws SQLException {
        checkOpen();
        return warnings;
    }

    @Override
    public synchronized void clearWarnings() {
        warnings = null;
    }

    // ------------------------------------------------------------------ life cycle

    /** Asks the server for a Pong (protocol section 8). */
    @Override
    public synchronized boolean isValid(int timeoutSeconds) throws SQLException {
        if (timeoutSeconds < 0) {
            throw new SQLException("the timeout cannot be negative", "HY000");
        }
        if (closed || client.isBroken()) {
            return false;
        }
        AmbitResultSet previous = open.remove(client);
        if (previous != null) {
            previous.closeFromConnection();
        }
        try {
            int before = networkTimeoutMs;
            client.setTimeout(timeoutSeconds * 1000);
            try {
                client.ping();
            } finally {
                if (!client.isBroken()) {
                    client.setTimeout(before);
                }
            }
            takeNotices();
            return true;
        } catch (IOException | ServerException e) {
            return false;
        }
    }

    @Override
    public void setNetworkTimeout(Executor executor, int milliseconds) throws SQLException {
        checkOpen();
        try {
            for (Client c : sessions.values()) {
                c.setTimeout(milliseconds);
            }
            networkTimeoutMs = milliseconds;
        } catch (SocketException e) {
            throw Errors.io(e);
        }
    }

    @Override
    public int getNetworkTimeout() {
        return networkTimeoutMs;
    }

    @Override
    public synchronized void close() throws SQLException {
        if (closed) {
            return;
        }
        closed = true;
        for (AmbitResultSet rs : open.values()) {
            rs.markClosed();
        }
        open.clear();
        IOException failure = null;
        for (Client c : sessions.values()) {
            try {
                c.close();
            } catch (IOException e) {
                failure = e;
            }
        }
        sessions.clear();
        if (failure != null) {
            throw Errors.io(failure);
        }
    }

    @Override
    public void abort(Executor executor) throws SQLException {
        close();
    }

    @Override
    public boolean isClosed() {
        return closed || client.isBroken();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw new SQLException("not a wrapper for " + iface.getName());
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this);
    }
}
