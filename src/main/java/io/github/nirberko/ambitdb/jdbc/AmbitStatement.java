package io.github.nirberko.ambitdb.jdbc;

import io.github.nirberko.ambitdb.jdbc.wire.Answer;
import io.github.nirberko.ambitdb.jdbc.wire.Messages.Column;
import io.github.nirberko.ambitdb.jdbc.wire.Protocol;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLWarning;
import java.util.List;

/**
 * Runs AmbitDB queries. Every query either returns a table ({@code reach}, {@code paths},
 * {@code diff}, ...) or nothing ({@code reload}); the one-line summary the server sends (such as
 * "CI deploy key reaches 4 things") is added as a warning, which tools show next to the result.
 */
public class AmbitStatement extends BaseStatement {
    final AmbitConnection connection;
    private AmbitResultSet resultSet;
    private int updateCount = -1;
    private long maxRows;
    private int fetchSize;
    private int queryTimeout;
    private int maxFieldSize;
    private boolean closed;
    private boolean closeOnCompletion;
    private boolean poolable;
    private SQLWarning warnings;

    AmbitStatement(AmbitConnection connection) {
        this.connection = connection;
    }

    // ------------------------------------------------------------------ running

    @Override
    public boolean execute(String sql) throws SQLException {
        checkOpen();
        String line = QueryText.normalize(sql);
        // The two queries tools send on their own (see ToolQueries); anything else goes as it is.
        if (ToolQueries.isSelectOne(line)) {
            return keepAlive();
        }
        ToolQueries.Browse browse = ToolQueries.browse(line);
        if (browse != null) {
            return run(browse.catalog(), browse.query(), List.of(browse.label()));
        }
        String readOnly = ToolQueries.edit(line);
        if (readOnly != null) {
            throw new SQLFeatureNotSupportedException(readOnly, "25006");
        }
        String why = ToolQueries.unsupported(line);
        if (why != null) {
            throw new SQLFeatureNotSupportedException(why, "0A000");
        }
        return run(line, List.of());
    }

    /** {@code select 1}: pings the server and answers one row holding 1. */
    private boolean keepAlive() throws SQLException {
        closeResultSet();
        updateCount = -1;
        warnings = null;
        if (!connection.isValid(10)) {
            throw new SQLNonTransientConnectionException("the AmbitDB server did not answer a ping", "08006");
        }
        List<Column> cols = List.of(new Column("1", Protocol.KIND_INT));
        resultSet = AmbitResultSet.ofList(this, cols, List.<Object[]>of(new Object[] {1L}));
        return true;
    }

    @Override
    public ResultSet executeQuery(String sql) throws SQLException {
        if (!execute(sql)) {
            throw new SQLException("this query returns no table; use execute() for it", "02000");
        }
        return resultSet;
    }

    @Override
    public int executeUpdate(String sql) throws SQLException {
        if (execute(sql)) {
            closeResultSet();
            throw new SQLException("this query returns a table; use executeQuery() for it", "HY000");
        }
        return updateCount;
    }

    /** Sends one query line and sets up the result set or update count. */
    boolean run(String line, List<String> params) throws SQLException {
        return run(null, line, params);
    }

    /** The same, on the database {@code database} (null: the connection's current one). */
    boolean run(String database, String line, List<String> params) throws SQLException {
        closeResultSet();
        updateCount = -1;
        warnings = null;
        if (line.isEmpty()) {
            throw new SQLException("the query is empty", "42000");
        }
        Answer answer = connection.run(database, line, params);
        if (answer.columns() == null) {
            if (answer.done() != null && answer.done().note() != null) {
                addWarning(answer.done().note());
            }
            updateCount = 0;
            return false;
        }
        resultSet = new AmbitResultSet(this, answer, maxRows);
        connection.opened(resultSet);
        return true;
    }

    void addWarning(String message) {
        SQLWarning w = new SQLWarning(message, "01000");
        if (warnings == null) {
            warnings = w;
        } else {
            warnings.setNextWarning(w);
        }
    }

    /** Called by a result set of this statement when it closes. */
    void resultSetClosed(AmbitResultSet rs) throws SQLException {
        if (rs == resultSet && closeOnCompletion) {
            close();
        }
    }

    private void closeResultSet() throws SQLException {
        if (resultSet != null) {
            AmbitResultSet rs = resultSet;
            resultSet = null;
            rs.close();
        }
    }

    void checkOpen() throws SQLException {
        if (closed) {
            throw Errors.closed("the statement");
        }
        if (connection.isClosed()) {
            throw Errors.closed("the connection");
        }
    }

    // ------------------------------------------------------------------ results

    @Override
    public ResultSet getResultSet() throws SQLException {
        checkOpen();
        return resultSet;
    }

    @Override
    public int getUpdateCount() throws SQLException {
        checkOpen();
        return updateCount;
    }

    @Override
    public long getLargeUpdateCount() throws SQLException {
        return getUpdateCount();
    }

    /** One query gives one result, so there is never a next one. */
    @Override
    public boolean getMoreResults() throws SQLException {
        checkOpen();
        closeResultSet();
        updateCount = -1;
        return false;
    }

    @Override
    public boolean getMoreResults(int current) throws SQLException {
        return getMoreResults();
    }

    // ------------------------------------------------------------------ settings

    @Override
    public int getMaxRows() throws SQLException {
        checkOpen();
        return (int) Math.min(maxRows, Integer.MAX_VALUE);
    }

    @Override
    public void setMaxRows(int max) throws SQLException {
        setLargeMaxRows(max);
    }

    @Override
    public long getLargeMaxRows() throws SQLException {
        checkOpen();
        return maxRows;
    }

    @Override
    public void setLargeMaxRows(long max) throws SQLException {
        checkOpen();
        if (max < 0) {
            throw new SQLException("max rows cannot be negative", "HY024");
        }
        maxRows = max;
    }

    /** Rows already arrive in batches the server picks; the hint is kept but not needed. */
    @Override
    public void setFetchSize(int rows) throws SQLException {
        checkOpen();
        if (rows < 0) {
            throw new SQLException("fetch size cannot be negative", "HY024");
        }
        fetchSize = rows;
    }

    @Override
    public int getFetchSize() throws SQLException {
        checkOpen();
        return fetchSize;
    }

    @Override
    public void setFetchDirection(int direction) throws SQLException {
        checkOpen();
        if (direction != ResultSet.FETCH_FORWARD) {
            throw new SQLException("AmbitDB result sets only go forward", "HY024");
        }
    }

    @Override
    public int getFetchDirection() {
        return ResultSet.FETCH_FORWARD;
    }

    /** Kept for tools that set it; the server has no way to stop a query in protocol version 1. */
    @Override
    public void setQueryTimeout(int seconds) throws SQLException {
        checkOpen();
        if (seconds < 0) {
            throw new SQLException("query timeout cannot be negative", "HY024");
        }
        queryTimeout = seconds;
    }

    @Override
    public int getQueryTimeout() throws SQLException {
        checkOpen();
        return queryTimeout;
    }

    @Override
    public void setMaxFieldSize(int max) throws SQLException {
        checkOpen();
        maxFieldSize = max;
    }

    @Override
    public int getMaxFieldSize() throws SQLException {
        checkOpen();
        return maxFieldSize;
    }

    @Override
    public void setEscapeProcessing(boolean enable) {
        // AmbitDB queries have no JDBC escape syntax to process.
    }

    @Override
    public int getResultSetConcurrency() {
        return ResultSet.CONCUR_READ_ONLY;
    }

    @Override
    public int getResultSetType() {
        return ResultSet.TYPE_FORWARD_ONLY;
    }

    @Override
    public int getResultSetHoldability() {
        return ResultSet.CLOSE_CURSORS_AT_COMMIT;
    }

    @Override
    public void setPoolable(boolean poolable) throws SQLException {
        checkOpen();
        this.poolable = poolable;
    }

    @Override
    public boolean isPoolable() throws SQLException {
        checkOpen();
        return poolable;
    }

    @Override
    public void closeOnCompletion() throws SQLException {
        checkOpen();
        closeOnCompletion = true;
    }

    @Override
    public boolean isCloseOnCompletion() throws SQLException {
        checkOpen();
        return closeOnCompletion;
    }

    @Override
    public SQLWarning getWarnings() throws SQLException {
        checkOpen();
        return warnings;
    }

    @Override
    public void clearWarnings() {
        warnings = null;
    }

    @Override
    public Connection getConnection() throws SQLException {
        checkOpen();
        return connection;
    }

    // ------------------------------------------------------------------ life cycle

    @Override
    public void close() throws SQLException {
        if (closed) {
            return;
        }
        closed = true;
        closeResultSet();
    }

    @Override
    public boolean isClosed() {
        return closed;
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
