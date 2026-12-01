package io.github.nirberko.ambitdb.jdbc;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Calendar;

/**
 * A query with {@code ?} placeholders: {@code reach from ? at ?}.
 *
 * <p>Each {@code ?} outside quotes becomes {@code $1}, {@code $2}, ... and the values travel as
 * protocol parameters (section 5.1). The server always reads a parameter as a value, never as a
 * query word, so user input cannot change what a query does.
 */
public final class AmbitPreparedStatement extends BasePreparedStatement {
    private final String text;
    private final String[] params;

    AmbitPreparedStatement(AmbitConnection connection, String sql) throws SQLException {
        super(connection);
        QueryText.Placeholders p = QueryText.placeholders(QueryText.normalize(sql));
        this.text = p.text();
        this.params = new String[p.count()];
    }

    // ------------------------------------------------------------------ running

    @Override
    public boolean execute() throws SQLException {
        checkOpen();
        String readOnly = ToolQueries.edit(text);
        if (readOnly != null) {
            throw new java.sql.SQLFeatureNotSupportedException(readOnly, "25006");
        }
        for (int i = 0; i < params.length; i++) {
            if (params[i] == null) {
                throw new SQLException("parameter " + (i + 1) + " has no value", "07001");
            }
        }
        return run(text, Arrays.asList(params));
    }

    @Override
    public ResultSet executeQuery() throws SQLException {
        if (!execute()) {
            throw new SQLException("this query returns no table; use execute() for it", "02000");
        }
        return getResultSet();
    }

    @Override
    public int executeUpdate() throws SQLException {
        if (execute()) {
            getResultSet().close();
            throw new SQLException("this query returns a table; use executeQuery() for it", "HY000");
        }
        return getUpdateCount();
    }

    // JDBC: the text-taking methods may not be used on a prepared statement.

    @Override
    public boolean execute(String sql) throws SQLException {
        throw new SQLException("a prepared statement runs its own query; call execute() without text", "HY000");
    }

    @Override
    public ResultSet executeQuery(String sql) throws SQLException {
        throw new SQLException("a prepared statement runs its own query; call executeQuery() without text", "HY000");
    }

    @Override
    public int executeUpdate(String sql) throws SQLException {
        throw new SQLException("a prepared statement runs its own query; call executeUpdate() without text", "HY000");
    }

    /** The columns are only known once the server answers, so this is {@code null} (allowed by JDBC). */
    @Override
    public ResultSetMetaData getMetaData() {
        return null;
    }

    // ------------------------------------------------------------------ parameters

    private void set(int index, String value) throws SQLException {
        checkOpen();
        if (index < 1 || index > params.length) {
            throw new SQLException(
                    "parameter " + index + " does not exist; the query has " + params.length, "07009");
        }
        params[index - 1] = value;
    }

    @Override
    public void clearParameters() throws SQLException {
        checkOpen();
        Arrays.fill(params, null);
    }

    @Override
    public void setNull(int index, int sqlType) throws SQLException {
        throw new SQLException("AmbitDB parameters cannot be null: parameter " + index, "22004");
    }

    @Override
    public void setNull(int index, int sqlType, String typeName) throws SQLException {
        setNull(index, sqlType);
    }

    @Override
    public void setString(int index, String x) throws SQLException {
        if (x == null) {
            setNull(index, Types.VARCHAR);
        }
        set(index, x);
    }

    @Override
    public void setNString(int index, String x) throws SQLException {
        setString(index, x);
    }

    @Override
    public void setBoolean(int index, boolean x) throws SQLException {
        set(index, Boolean.toString(x));
    }

    @Override
    public void setByte(int index, byte x) throws SQLException {
        set(index, Byte.toString(x));
    }

    @Override
    public void setShort(int index, short x) throws SQLException {
        set(index, Short.toString(x));
    }

    @Override
    public void setInt(int index, int x) throws SQLException {
        set(index, Integer.toString(x));
    }

    @Override
    public void setLong(int index, long x) throws SQLException {
        set(index, Long.toString(x));
    }

    @Override
    public void setFloat(int index, float x) throws SQLException {
        set(index, Float.toString(x));
    }

    @Override
    public void setDouble(int index, double x) throws SQLException {
        set(index, Double.toString(x));
    }

    @Override
    public void setBigDecimal(int index, BigDecimal x) throws SQLException {
        if (x == null) {
            setNull(index, Types.DECIMAL);
        }
        set(index, x.toPlainString());
    }

    /** Days are sent as YYYY-MM-DD, the form the query language reads. */
    @Override
    public void setDate(int index, Date x) throws SQLException {
        if (x == null) {
            setNull(index, Types.DATE);
        }
        set(index, x.toLocalDate().toString());
    }

    @Override
    public void setDate(int index, Date x, Calendar cal) throws SQLException {
        setDate(index, x);
    }

    @Override
    public void setObject(int index, Object x) throws SQLException {
        set(index, toParam(index, x));
    }

    @Override
    public void setObject(int index, Object x, int targetSqlType) throws SQLException {
        setObject(index, x);
    }

    @Override
    public void setObject(int index, Object x, int targetSqlType, int scaleOrLength) throws SQLException {
        setObject(index, x);
    }

    private String toParam(int index, Object x) throws SQLException {
        if (x == null) {
            setNull(index, Types.NULL);
        }
        if (x instanceof String || x instanceof Character || x instanceof Boolean) {
            return x.toString();
        }
        if (x instanceof BigDecimal) {
            return ((BigDecimal) x).toPlainString();
        }
        if (x instanceof Number) {
            return x.toString();
        }
        if (x instanceof LocalDate) {
            return x.toString();
        }
        if (x instanceof Date) {
            return ((Date) x).toLocalDate().toString();
        }
        if (x instanceof java.util.Date) {
            return ((java.util.Date) x).toInstant().atZone(ZoneId.systemDefault()).toLocalDate().toString();
        }
        throw new SQLException(
                "parameter " + index + " is a " + x.getClass().getName()
                        + "; AmbitDB takes text, numbers and dates",
                "22023");
    }
}
