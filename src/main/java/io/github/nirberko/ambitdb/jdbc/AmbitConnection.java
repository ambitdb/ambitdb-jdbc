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
 * One session with an AmbitDB server.
 *
 * <p>AmbitDB is read-only over the network and has no transactions: auto-commit is always on,
 * {@code commit} and {@code rollback} do nothing, and the isolation level is "none".
 *
 * <p>One answer is read at a time. Starting a new query while a result set is still open reads
 * and drops the rest of that result set first, and closes it.
 */
public final class AmbitConnection extends BaseConnection {
    private final Client client;
    private final ConnectionUrl url;
    private final Properties clientInfo = new Properties();
    private SQLWarning warnings;
    private AmbitResultSet open;
    private boolean closed;
    private int networkTimeoutMs;

    AmbitConnection(Client client, ConnectionUrl url) {
        this.client = client;
        this.url = url;
        this.networkTimeoutMs = url.socketTimeoutMs();
        Welcome w = client.welcome();
        if (w.warning() != null) {
            addWarning("server: " + w.warning());
        }
    }

    // ------------------------------------------------------------------ running queries

    /** Sends one query line and returns its answer, after closing any result set still open. */
    synchronized Answer run(String line, List<String> params) throws SQLException {
        checkOpen();
        if (open != null) {
            open.closeFromConnection();
            open = null;
        }
        try {
            Answer a = client.query(line, params);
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
     * Runs a query for the driver itself (such as {@code stats} for the database tree) and reads
     * every row at once. Like any query, it closes a result set still open on this connection.
     */
    synchronized List<Object[]> fetchAll(String line) throws SQLException {
        Answer a = run(line, List.of());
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

    /** Records the result set that is now reading from the connection. */
    synchronized void opened(AmbitResultSet rs) {
        open = rs;
    }

    synchronized void finished(AmbitResultSet rs) {
        if (open == rs) {
            open = null;
        }
        takeNotices();
    }

    /** Server notices (such as "the database was reloaded") become connection warnings. */
    private void takeNotices() {
        for (String n : client.takeNotices()) {
            addWarning("server: " + n);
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

    Welcome welcome() {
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
     * A connection keeps the database it opened. Asking for another one leaves a warning: open
     * a new connection with that database in the URL instead.
     */
    @Override
    public void setCatalog(String catalog) {
        String current = getCatalog();
        if (catalog != null && !catalog.isEmpty() && current != null && !catalog.equals(current)) {
            addWarning("this connection stays on the database '" + current
                    + "'; open another connection to use '" + catalog + "'");
        }
    }

    /** The database this connection uses (protocol 1.1), or {@code null} from a 1.0 server. */
    @Override
    public String getCatalog() {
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
        if (open != null) {
            open.closeFromConnection();
            open = null;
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
            client.setTimeout(milliseconds);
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
        if (open != null) {
            open.markClosed();
            open = null;
        }
        try {
            client.close();
        } catch (IOException e) {
            throw Errors.io(e);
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
