package io.github.nirberko.ambitdb.jdbc;

import io.github.nirberko.ambitdb.jdbc.wire.Answer;
import io.github.nirberko.ambitdb.jdbc.wire.Messages.Column;
import io.github.nirberko.ambitdb.jdbc.wire.ServerException;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLDataException;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Calendar;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A forward-only, read-only table of results.
 *
 * <p>Values are text, whole numbers or days. Each column has one kind (see
 * {@link ResultSetMetaData#getColumnType}): {@code VARCHAR}, {@code BIGINT} or {@code DATE}.
 * Rows from the server are read one batch at a time as {@link #next()} asks for them.
 */
public final class AmbitResultSet extends BaseResultSet {
    /** Where rows come from: a server answer, or a list made by the driver (metadata). */
    interface Rows {
        Object[] next() throws SQLException;

        /** Drops rows not read yet. */
        void close() throws SQLException;

        /** The server's one-line summary, once all rows were read; may be null. */
        default String note() {
            return null;
        }
    }

    private final AmbitStatement statement;
    private final List<Column> columns;
    private final Map<String, Integer> byLabel = new HashMap<>();
    private final Rows rows;
    private final long maxRows;
    private Object[] current;
    private Object[] peeked;
    private boolean hasPeeked;
    private long rowNumber;
    private boolean afterLast;
    private boolean exhausted;
    private boolean closed;
    private boolean wasNull;
    private int fetchSize;
    private SQLWarning warnings;

    AmbitResultSet(AmbitStatement statement, Answer answer, long maxRows) {
        this(statement, answer.columns(), new AnswerRows(answer), maxRows);
    }

    AmbitResultSet(AmbitStatement statement, List<Column> columns, Rows rows, long maxRows) {
        this.statement = statement;
        this.columns = columns;
        this.rows = rows;
        this.maxRows = maxRows;
        for (int i = columns.size() - 1; i >= 0; i--) {
            byLabel.put(columns.get(i).name().toLowerCase(Locale.ROOT), i + 1); // first one wins
        }
    }

    /** A result set over rows made by the driver, such as metadata answers. */
    static AmbitResultSet ofList(List<Column> columns, List<Object[]> list) {
        return ofList(null, columns, list);
    }

    /** The same, belonging to a statement (for answers the driver gives itself). */
    static AmbitResultSet ofList(AmbitStatement statement, List<Column> columns, List<Object[]> list) {
        Iterator<Object[]> it = list.iterator();
        return new AmbitResultSet(statement, columns, new Rows() {
            @Override
            public Object[] next() {
                return it.hasNext() ? it.next() : null;
            }

            @Override
            public void close() {}
        }, 0);
    }

    // ------------------------------------------------------------------ moving

    @Override
    public boolean next() throws SQLException {
        checkOpen();
        Object[] row = pull();
        if (row == null) {
            if (current != null || rowNumber > 0) {
                afterLast = true;
            }
            current = null;
            return false;
        }
        current = row;
        rowNumber++;
        return true;
    }

    private Object[] pull() throws SQLException {
        if (hasPeeked) {
            hasPeeked = false;
            return peeked;
        }
        if (exhausted) {
            return null;
        }
        Object[] row;
        try {
            row = (maxRows > 0 && rowNumber >= maxRows) ? null : rows.next();
        } catch (SQLException e) {
            // The answer ended with an error part way: nothing more will come.
            exhausted = true;
            released();
            throw e;
        }
        if (row == null) {
            finish();
        }
        return row;
    }

    private Object[] peek() throws SQLException {
        if (!hasPeeked) {
            peeked = pull();
            hasPeeked = true;
        }
        return peeked;
    }

    /** All rows were read (or the max-rows limit was reached): release the connection. */
    private void finish() throws SQLException {
        if (exhausted) {
            return;
        }
        exhausted = true;
        try {
            rows.close();
        } finally {
            released();
        }
        String note = rows.note();
        if (note != null) {
            addWarning(note);
            if (statement != null) {
                statement.addWarning(note);
            }
        }
    }

    private void addWarning(String message) {
        SQLWarning w = new SQLWarning(message, "01000");
        if (warnings == null) {
            warnings = w;
        } else {
            warnings.setNextWarning(w);
        }
    }

    @Override
    public boolean isBeforeFirst() throws SQLException {
        checkOpen();
        return rowNumber == 0 && peek() != null;
    }

    @Override
    public boolean isAfterLast() throws SQLException {
        checkOpen();
        return afterLast;
    }

    @Override
    public boolean isFirst() throws SQLException {
        checkOpen();
        return current != null && rowNumber == 1;
    }

    @Override
    public boolean isLast() throws SQLException {
        checkOpen();
        return current != null && peek() == null;
    }

    @Override
    public int getRow() throws SQLException {
        checkOpen();
        return current == null ? 0 : (int) Math.min(rowNumber, Integer.MAX_VALUE);
    }

    // ------------------------------------------------------------------ reading values

    private Object value(int column) throws SQLException {
        checkOpen();
        if (current == null) {
            throw new SQLException("there is no current row; call next() first", "24000");
        }
        if (column < 1 || column > columns.size()) {
            throw new SQLException("column " + column + " does not exist; there are " + columns.size(), "07009");
        }
        Object v = current[column - 1];
        wasNull = v == null;
        return v;
    }

    private SQLException wrongKind(int column, Object v, String wanted) {
        return new SQLDataException(
                "column " + columns.get(column - 1).name() + " holds " + describe(v) + ", not " + wanted, "22018");
    }

    private static String describe(Object v) {
        if (v instanceof Long) {
            return "a number";
        }
        if (v instanceof LocalDate) {
            return "a day";
        }
        return "text";
    }

    @Override
    public boolean wasNull() throws SQLException {
        checkOpen();
        return wasNull;
    }

    @Override
    public String getString(int column) throws SQLException {
        Object v = value(column);
        return v == null ? null : v.toString(); // a LocalDate prints as YYYY-MM-DD
    }

    @Override
    public String getNString(int column) throws SQLException {
        return getString(column);
    }

    @Override
    public long getLong(int column) throws SQLException {
        Object v = value(column);
        if (v == null) {
            return 0;
        }
        if (v instanceof Long) {
            return (Long) v;
        }
        if (v instanceof String) {
            try {
                return Long.parseLong(((String) v).trim());
            } catch (NumberFormatException e) {
                throw wrongKind(column, v, "a number");
            }
        }
        throw wrongKind(column, v, "a number");
    }

    @Override
    public int getInt(int column) throws SQLException {
        long n = getLong(column);
        if (n < Integer.MIN_VALUE || n > Integer.MAX_VALUE) {
            throw new SQLDataException("column " + columns.get(column - 1).name() + " holds " + n + ", too large for an int", "22003");
        }
        return (int) n;
    }

    @Override
    public short getShort(int column) throws SQLException {
        long n = getLong(column);
        if (n < Short.MIN_VALUE || n > Short.MAX_VALUE) {
            throw new SQLDataException("column " + columns.get(column - 1).name() + " holds " + n + ", too large for a short", "22003");
        }
        return (short) n;
    }

    @Override
    public byte getByte(int column) throws SQLException {
        long n = getLong(column);
        if (n < Byte.MIN_VALUE || n > Byte.MAX_VALUE) {
            throw new SQLDataException("column " + columns.get(column - 1).name() + " holds " + n + ", too large for a byte", "22003");
        }
        return (byte) n;
    }

    @Override
    public double getDouble(int column) throws SQLException {
        return getLong(column);
    }

    @Override
    public float getFloat(int column) throws SQLException {
        return getLong(column);
    }

    @Override
    public BigDecimal getBigDecimal(int column) throws SQLException {
        Object v = value(column);
        return v == null ? null : BigDecimal.valueOf(getLong(column));
    }

    @Override
    public boolean getBoolean(int column) throws SQLException {
        Object v = value(column);
        if (v == null) {
            return false;
        }
        if (v instanceof Long) {
            return (Long) v != 0;
        }
        if (v instanceof String) {
            String s = ((String) v).trim().toLowerCase(Locale.ROOT);
            if (s.equals("true") || s.equals("1") || s.equals("yes")) {
                return true;
            }
            if (s.equals("false") || s.equals("0") || s.equals("no") || s.isEmpty()) {
                return false;
            }
        }
        throw wrongKind(column, v, "true or false");
    }

    private LocalDate day(int column) throws SQLException {
        Object v = value(column);
        if (v == null) {
            return null;
        }
        if (v instanceof LocalDate) {
            return (LocalDate) v;
        }
        if (v instanceof String) {
            try {
                return LocalDate.parse(((String) v).trim());
            } catch (DateTimeParseException e) {
                throw wrongKind(column, v, "a day");
            }
        }
        throw wrongKind(column, v, "a day");
    }

    @Override
    public Date getDate(int column) throws SQLException {
        LocalDate d = day(column);
        return d == null ? null : Date.valueOf(d);
    }

    @Override
    public Date getDate(int column, Calendar cal) throws SQLException {
        return getDate(column);
    }

    /** A day as the start of that day. */
    @Override
    public Timestamp getTimestamp(int column) throws SQLException {
        LocalDate d = day(column);
        return d == null ? null : Timestamp.valueOf(d.atStartOfDay());
    }

    @Override
    public Timestamp getTimestamp(int column, Calendar cal) throws SQLException {
        return getTimestamp(column);
    }

    /** Text as {@link String}, numbers as {@link Long}, days as {@link java.sql.Date}. */
    @Override
    public Object getObject(int column) throws SQLException {
        Object v = value(column);
        return v instanceof LocalDate ? Date.valueOf((LocalDate) v) : v;
    }

    @Override
    public <T> T getObject(int column, Class<T> type) throws SQLException {
        if (type == null) {
            throw new SQLException("the type cannot be null", "HY009");
        }
        Object v = value(column);
        if (v == null) {
            return null;
        }
        Object out;
        if (type == String.class) {
            out = getString(column);
        } else if (type == Long.class) {
            out = getLong(column);
        } else if (type == Integer.class) {
            out = getInt(column);
        } else if (type == Short.class) {
            out = getShort(column);
        } else if (type == BigDecimal.class) {
            out = getBigDecimal(column);
        } else if (type == Boolean.class) {
            out = getBoolean(column);
        } else if (type == LocalDate.class) {
            out = day(column);
        } else if (type == Date.class) {
            out = getDate(column);
        } else if (type == Timestamp.class) {
            out = getTimestamp(column);
        } else if (type == Object.class) {
            out = getObject(column);
        } else {
            throw new SQLException("cannot give column " + column + " as " + type.getName(), "22023");
        }
        return type.cast(out);
    }

    // ------------------------------------------------------------------ the same, by column name

    @Override
    public int findColumn(String label) throws SQLException {
        checkOpen();
        Integer i = label == null ? null : byLabel.get(label.toLowerCase(Locale.ROOT));
        if (i == null) {
            throw new SQLException("there is no column named '" + label + "'", "42S22");
        }
        return i;
    }

    @Override
    public String getString(String label) throws SQLException {
        return getString(findColumn(label));
    }

    @Override
    public String getNString(String label) throws SQLException {
        return getString(findColumn(label));
    }

    @Override
    public long getLong(String label) throws SQLException {
        return getLong(findColumn(label));
    }

    @Override
    public int getInt(String label) throws SQLException {
        return getInt(findColumn(label));
    }

    @Override
    public short getShort(String label) throws SQLException {
        return getShort(findColumn(label));
    }

    @Override
    public byte getByte(String label) throws SQLException {
        return getByte(findColumn(label));
    }

    @Override
    public double getDouble(String label) throws SQLException {
        return getDouble(findColumn(label));
    }

    @Override
    public float getFloat(String label) throws SQLException {
        return getFloat(findColumn(label));
    }

    @Override
    public BigDecimal getBigDecimal(String label) throws SQLException {
        return getBigDecimal(findColumn(label));
    }

    @Override
    public boolean getBoolean(String label) throws SQLException {
        return getBoolean(findColumn(label));
    }

    @Override
    public Date getDate(String label) throws SQLException {
        return getDate(findColumn(label));
    }

    @Override
    public Date getDate(String label, Calendar cal) throws SQLException {
        return getDate(findColumn(label));
    }

    @Override
    public Timestamp getTimestamp(String label) throws SQLException {
        return getTimestamp(findColumn(label));
    }

    @Override
    public Timestamp getTimestamp(String label, Calendar cal) throws SQLException {
        return getTimestamp(findColumn(label));
    }

    @Override
    public Object getObject(String label) throws SQLException {
        return getObject(findColumn(label));
    }

    @Override
    public <T> T getObject(String label, Class<T> type) throws SQLException {
        return getObject(findColumn(label), type);
    }

    // ------------------------------------------------------------------ about the result set

    @Override
    public ResultSetMetaData getMetaData() throws SQLException {
        checkOpen();
        return new AmbitResultSetMetaData(columns);
    }

    @Override
    public Statement getStatement() {
        return statement;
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
    public int getType() {
        return ResultSet.TYPE_FORWARD_ONLY;
    }

    @Override
    public int getConcurrency() {
        return ResultSet.CONCUR_READ_ONLY;
    }

    @Override
    public int getHoldability() {
        return ResultSet.CLOSE_CURSORS_AT_COMMIT;
    }

    @Override
    public int getFetchDirection() {
        return ResultSet.FETCH_FORWARD;
    }

    @Override
    public void setFetchDirection(int direction) throws SQLException {
        checkOpen();
        if (direction != ResultSet.FETCH_FORWARD) {
            throw new SQLException("AmbitDB result sets only go forward", "HY024");
        }
    }

    @Override
    public int getFetchSize() {
        return fetchSize;
    }

    @Override
    public void setFetchSize(int rows) throws SQLException {
        checkOpen();
        if (rows < 0) {
            throw new SQLException("fetch size cannot be negative", "HY024");
        }
        fetchSize = rows;
    }

    // ------------------------------------------------------------------ closing

    /** Closes the result set, reading and dropping any rows the server is still sending. */
    @Override
    public void close() throws SQLException {
        if (closed) {
            return;
        }
        closed = true;
        current = null;
        try {
            if (!exhausted) {
                exhausted = true;
                rows.close();
            }
        } finally {
            released();
            if (statement != null) {
                statement.resultSetClosed(this);
            }
        }
    }

    /** Tells the connection this result set no longer reads from it. */
    private void released() {
        if (statement != null) {
            statement.connection.finished(this);
        }
    }

    /** The connection needs to send another query: drop the rest and close. */
    void closeFromConnection() {
        try {
            close();
        } catch (SQLException e) {
            // The connection reports its own failures when it is used next.
        }
    }

    /** The connection itself is closing: nothing more can be read. */
    void markClosed() {
        closed = true;
        exhausted = true;
        current = null;
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    private void checkOpen() throws SQLException {
        if (closed) {
            throw Errors.closed("the result set");
        }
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

    /** Rows read from a server answer. */
    private static final class AnswerRows implements Rows {
        private final Answer answer;

        AnswerRows(Answer answer) {
            this.answer = answer;
        }

        @Override
        public Object[] next() throws SQLException {
            try {
                return answer.nextRow();
            } catch (ServerException e) {
                throw Errors.from(e);
            } catch (IOException e) {
                throw Errors.io(e);
            }
        }

        @Override
        public void close() throws SQLException {
            try {
                answer.drain();
            } catch (IOException e) {
                throw Errors.io(e);
            }
        }

        @Override
        public String note() {
            return answer.done() == null ? null : answer.done().note();
        }
    }
}
