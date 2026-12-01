package io.github.nirberko.ambitdb.jdbc;

import io.github.nirberko.ambitdb.jdbc.wire.Messages.Column;
import io.github.nirberko.ambitdb.jdbc.wire.Protocol;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;

/** Names and kinds of a result's columns: text is VARCHAR, int is BIGINT, date is DATE. */
public final class AmbitResultSetMetaData extends BaseResultSetMetaData {
    private final List<Column> columns;

    AmbitResultSetMetaData(List<Column> columns) {
        this.columns = columns;
    }

    private Column col(int column) throws SQLException {
        if (column < 1 || column > columns.size()) {
            throw new SQLException("column " + column + " does not exist; there are " + columns.size(), "07009");
        }
        return columns.get(column - 1);
    }

    @Override
    public int getColumnCount() {
        return columns.size();
    }

    @Override
    public String getColumnName(int column) throws SQLException {
        return col(column).name();
    }

    @Override
    public String getColumnLabel(int column) throws SQLException {
        return col(column).name();
    }

    @Override
    public int getColumnType(int column) throws SQLException {
        switch (col(column).kind()) {
            case Protocol.KIND_INT:
                return Types.BIGINT;
            case Protocol.KIND_DATE:
                return Types.DATE;
            default:
                return Types.VARCHAR;
        }
    }

    /** The AmbitDB kind: text, int or date. */
    @Override
    public String getColumnTypeName(int column) throws SQLException {
        switch (col(column).kind()) {
            case Protocol.KIND_INT:
                return "int";
            case Protocol.KIND_DATE:
                return "date";
            default:
                return "text";
        }
    }

    @Override
    public String getColumnClassName(int column) throws SQLException {
        switch (col(column).kind()) {
            case Protocol.KIND_INT:
                return Long.class.getName();
            case Protocol.KIND_DATE:
                return java.sql.Date.class.getName();
            default:
                return String.class.getName();
        }
    }

    @Override
    public int getColumnDisplaySize(int column) throws SQLException {
        switch (col(column).kind()) {
            case Protocol.KIND_INT:
                return 20;
            case Protocol.KIND_DATE:
                return 10;
            default:
                return 64;
        }
    }

    @Override
    public int getPrecision(int column) throws SQLException {
        switch (col(column).kind()) {
            case Protocol.KIND_INT:
                return 19;
            case Protocol.KIND_DATE:
                return 10;
            default:
                return 0; // no fixed length
        }
    }

    @Override
    public int getScale(int column) throws SQLException {
        col(column);
        return 0;
    }

    @Override
    public int isNullable(int column) throws SQLException {
        col(column);
        return ResultSetMetaData.columnNullableUnknown;
    }

    @Override
    public boolean isSigned(int column) throws SQLException {
        return col(column).kind() == Protocol.KIND_INT;
    }

    @Override
    public boolean isCaseSensitive(int column) throws SQLException {
        return col(column).kind() == Protocol.KIND_TEXT;
    }

    @Override
    public boolean isAutoIncrement(int column) throws SQLException {
        col(column);
        return false;
    }

    @Override
    public boolean isSearchable(int column) throws SQLException {
        col(column);
        return false;
    }

    @Override
    public boolean isCurrency(int column) throws SQLException {
        col(column);
        return false;
    }

    @Override
    public boolean isReadOnly(int column) throws SQLException {
        col(column);
        return true;
    }

    @Override
    public boolean isWritable(int column) throws SQLException {
        col(column);
        return false;
    }

    @Override
    public boolean isDefinitelyWritable(int column) throws SQLException {
        col(column);
        return false;
    }

    @Override
    public String getSchemaName(int column) throws SQLException {
        col(column);
        return "";
    }

    @Override
    public String getTableName(int column) throws SQLException {
        col(column);
        return "";
    }

    @Override
    public String getCatalogName(int column) throws SQLException {
        col(column);
        return "";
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
