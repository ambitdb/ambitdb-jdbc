package io.github.nirberko.ambitdb.jdbc;

import io.github.nirberko.ambitdb.jdbc.wire.Messages.Column;
import io.github.nirberko.ambitdb.jdbc.wire.Protocol;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.RowIdLifetime;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What tools learn about AmbitDB when they connect.
 *
 * <p>AmbitDB has no tables, schemas or SQL: it answers questions in its own query language. So
 * the catalog questions tools ask (tables, columns, keys, procedures, ...) get empty answers with
 * the standard JDBC column names, which lets tools such as DataGrip connect and open a console
 * without errors. Every "supports ..." question not answered here is "no".
 */
public final class AmbitDatabaseMetaData extends BaseDatabaseMetaData {
    private final AmbitConnection connection;

    AmbitDatabaseMetaData(AmbitConnection connection) {
        this.connection = connection;
    }

    // ------------------------------------------------------------------ names and versions

    @Override
    public String getDatabaseProductName() {
        return "AmbitDB";
    }

    /** The server's version, from its Welcome (for example "0.1.0"). */
    @Override
    public String getDatabaseProductVersion() {
        String server = connection.welcome().server();
        int space = server.lastIndexOf(' ');
        return space < 0 ? server : server.substring(space + 1);
    }

    @Override
    public int getDatabaseMajorVersion() {
        return versionPart(0);
    }

    @Override
    public int getDatabaseMinorVersion() {
        return versionPart(1);
    }

    private int versionPart(int i) {
        String[] parts = getDatabaseProductVersion().split("[.-]");
        try {
            return i < parts.length ? Integer.parseInt(parts[i]) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @Override
    public String getDriverName() {
        return "AmbitDB JDBC driver";
    }

    @Override
    public String getDriverVersion() {
        return Version.TEXT;
    }

    @Override
    public int getDriverMajorVersion() {
        return Version.MAJOR;
    }

    @Override
    public int getDriverMinorVersion() {
        return Version.MINOR;
    }

    @Override
    public int getJDBCMajorVersion() {
        return 4;
    }

    @Override
    public int getJDBCMinorVersion() {
        return 2;
    }

    @Override
    public String getURL() {
        return connection.url().url();
    }

    /** The user the token belongs to; empty when the server has no users. */
    @Override
    public String getUserName() {
        String user = connection.welcome().user();
        return user == null ? "" : user;
    }

    @Override
    public Connection getConnection() {
        return connection;
    }

    // ------------------------------------------------------------------ the query language

    /** The AmbitDB query words, so tools can highlight them. */
    @Override
    public String getSQLKeywords() {
        return "reach,paths,diff,pairs,stats,use,rules,help,reload,databases,since,until,why,rule,limit,count,none";
    }

    @Override
    public String getIdentifierQuoteString() {
        return "\"";
    }

    @Override
    public String getSearchStringEscape() {
        return "\\";
    }

    @Override
    public String getCatalogSeparator() {
        return ".";
    }

    @Override
    public String getCatalogTerm() {
        return "database";
    }

    @Override
    public String getSchemaTerm() {
        return "schema";
    }

    @Override
    public String getProcedureTerm() {
        return "procedure";
    }

    @Override
    public boolean supportsMixedCaseIdentifiers() {
        return true; // names are matched exactly
    }

    @Override
    public boolean storesMixedCaseIdentifiers() {
        return true;
    }

    @Override
    public boolean supportsMixedCaseQuotedIdentifiers() {
        return true;
    }

    @Override
    public boolean storesMixedCaseQuotedIdentifiers() {
        return true;
    }

    // ------------------------------------------------------------------ behaviour

    @Override
    public boolean isReadOnly() {
        return true;
    }

    @Override
    public int getDefaultTransactionIsolation() {
        return Connection.TRANSACTION_NONE;
    }

    @Override
    public boolean supportsTransactionIsolationLevel(int level) {
        return level == Connection.TRANSACTION_NONE;
    }

    @Override
    public boolean supportsResultSetType(int type) {
        return type == ResultSet.TYPE_FORWARD_ONLY;
    }

    @Override
    public boolean supportsResultSetConcurrency(int type, int concurrency) {
        return type == ResultSet.TYPE_FORWARD_ONLY && concurrency == ResultSet.CONCUR_READ_ONLY;
    }

    @Override
    public boolean supportsResultSetHoldability(int holdability) {
        return holdability == ResultSet.CLOSE_CURSORS_AT_COMMIT;
    }

    @Override
    public int getResultSetHoldability() {
        return ResultSet.CLOSE_CURSORS_AT_COMMIT;
    }

    @Override
    public int getSQLStateType() {
        return DatabaseMetaData.sqlStateSQL;
    }

    @Override
    public RowIdLifetime getRowIdLifetime() {
        return RowIdLifetime.ROWID_UNSUPPORTED;
    }

    @Override
    public boolean nullPlusNonNullIsNull() {
        return true;
    }

    // ------------------------------------------------------------------ the database tree

    /*
     * Tools show a database as schemas holding tables. AmbitDB has no tables, so for browsing it
     * shows two schemas: "things", with one entry per type of thing, and "connections", with one
     * entry per kind of connection, each with its count. They are labels to look at, not tables:
     * the rows are reached with queries such as `reach` and `pairs`.
     */

    static final String THINGS = "things";
    static final String CONNECTIONS = "connections";
    static final String THING_TYPE = "THING TYPE";
    static final String CONNECTION_KIND = "CONNECTION KIND";

    @Override
    public ResultSet getSchemas() throws SQLException {
        return getSchemas(null, null);
    }

    @Override
    public ResultSet getSchemas(String catalog, String schemaPattern) throws SQLException {
        List<Object[]> rows = new ArrayList<>();
        for (String db : catalogs(catalog)) {
            for (String schema : List.of(CONNECTIONS, THINGS)) {
                if (Like.matches(schemaPattern, schema)) {
                    rows.add(new Object[] {schema, db});
                }
            }
        }
        // JDBC orders schemas by catalog, then name.
        rows.sort(java.util.Comparator.comparing((Object[] r) -> r[1] == null ? "" : (String) r[1])
                .thenComparing(r -> (String) r[0]));
        return AmbitResultSet.ofList(columns("getSchemas"), rows);
    }

    @Override
    public ResultSet getTableTypes() throws SQLException {
        List<Object[]> rows = List.of(new Object[] {CONNECTION_KIND}, new Object[] {THING_TYPE});
        return AmbitResultSet.ofList(columns("getTableTypes"), rows);
    }

    /** One entry per type of thing and kind of connection, from each database's {@code stats}. */
    @Override
    public ResultSet getTables(String catalog, String schemaPattern, String tablePattern, String[] types)
            throws SQLException {
        List<Object[]> rows = new ArrayList<>();
        for (String db : catalogs(catalog)) {
            for (Entry e : entries(db)) {
                if (Like.matches(schemaPattern, e.schema)
                        && Like.matches(tablePattern, e.name)
                        && (types == null || List.of(types).contains(e.tableType()))) {
                    rows.add(new Object[] {db, e.schema, e.name, e.tableType(), e.remark(), null, null, null, null, null});
                }
            }
        }
        // JDBC orders tables by type, then catalog, schema and name.
        rows.sort(java.util.Comparator.comparing((Object[] r) -> (String) r[3])
                .thenComparing(r -> r[0] == null ? "" : (String) r[0])
                .thenComparing(r -> (String) r[1])
                .thenComparing(r -> (String) r[2]));
        return AmbitResultSet.ofList(columns("getTables"), rows);
    }

    /** What every thing has (id, name) and what every connection has (from, to, start, end). */
    @Override
    public ResultSet getColumns(String catalog, String schemaPattern, String tablePattern, String columnPattern)
            throws SQLException {
        List<Object[]> rows = new ArrayList<>();
        for (String db : catalogs(catalog)) {
            for (Entry e : entries(db)) {
                if (!Like.matches(schemaPattern, e.schema) || !Like.matches(tablePattern, e.name)) {
                    continue;
                }
                List<Object[]> fields = e.schema.equals(THINGS)
                        ? List.of(field("id", Types.VARCHAR, "text", "the thing's id"),
                                field("name", Types.VARCHAR, "text", "the thing's display name"))
                        : List.of(field("from", Types.VARCHAR, "text", "the id it starts at"),
                                field("to", Types.VARCHAR, "text", "the id it ends at"),
                                field("start", Types.DATE, "date", "first day it existed; empty: always"),
                                field("end", Types.DATE, "date", "first day it no longer existed; empty: still exists"));
                long position = 0;
                for (Object[] f : fields) {
                    position++;
                    if (Like.matches(columnPattern, (String) f[0])) {
                        rows.add(new Object[] {
                            db, e.schema, e.name, f[0], f[1], f[2], f[1].equals((long) Types.DATE) ? 10L : 0L, null, 0L, 10L,
                            (long) DatabaseMetaData.columnNullable, f[3], null, null, null, null, position, "YES",
                            null, null, null, null, "NO", "NO",
                        });
                    }
                }
            }
        }
        return AmbitResultSet.ofList(columns("getColumns"), rows);
    }

    private static Object[] field(String name, int type, String typeName, String remark) {
        return new Object[] {name, (long) type, typeName, remark};
    }

    /**
     * The databases a catalog argument covers. JDBC: null does not filter (every database the
     * user may open); a name is that database; "" means "without a catalog", which for AmbitDB
     * is the connection's current database.
     */
    private List<String> catalogs(String catalog) throws SQLException {
        String current = connection.getCatalog();
        if (catalog == null) {
            List<String> all = connection.databases();
            if (all.isEmpty()) {
                return java.util.Collections.singletonList(current);
            }
            return all;
        }
        if (catalog.isEmpty()) {
            return java.util.Collections.singletonList(current);
        }
        return connection.databases().contains(catalog) ? List.of(catalog) : List.of();
    }

    /** One type of thing or kind of connection, and how many there are. */
    private record Entry(String schema, String name, long count) {
        String tableType() {
            return schema.equals(THINGS) ? THING_TYPE : CONNECTION_KIND;
        }

        String remark() {
            return count + (schema.equals(THINGS) ? (count == 1 ? " thing" : " things") : (count == 1 ? " connection" : " connections"));
        }
    }

    /**
     * Types and kinds in database {@code db} (null: the current one) with their counts, from
     * {@code stats}: rows of (thing|connection, label, count).
     */
    private List<Entry> entries(String db) throws SQLException {
        List<Entry> out = new ArrayList<>();
        for (Object[] row : connection.fetchAll(db, "stats")) {
            String schema = "thing".equals(row[0]) ? THINGS : CONNECTIONS;
            out.add(new Entry(schema, (String) row[1], row[2] == null ? 0 : (Long) row[2]));
        }
        return out;
    }

    // ------------------------------------------------------------------ catalog questions

    /** Every database this user may open on the server. */
    @Override
    public ResultSet getCatalogs() throws SQLException {
        List<Object[]> rows = new ArrayList<>();
        for (String db : connection.databases()) {
            rows.add(new Object[] {db});
        }
        rows.sort(java.util.Comparator.comparing(r -> (String) r[0]));
        return AmbitResultSet.ofList(columns("getCatalogs"), rows);
    }

    /** Names such as {@code acme.things.key}: a database, then a schema, then a type or kind. */
    @Override
    public boolean isCatalogAtStart() {
        return true;
    }

    @Override
    public boolean supportsCatalogsInDataManipulation() {
        return true;
    }

    @Override
    public boolean supportsCatalogsInTableDefinitions() {
        return true;
    }

    /** The three kinds of value AmbitDB answers with. */
    @Override
    public ResultSet getTypeInfo() throws SQLException {
        List<Object[]> rows = new ArrayList<>();
        rows.add(typeRow("text", Types.VARCHAR, 0, "\"", "\"", true));
        rows.add(typeRow("int", Types.BIGINT, 19, null, null, false));
        rows.add(typeRow("date", Types.DATE, 10, null, null, false));
        return AmbitResultSet.ofList(columns("getTypeInfo"), rows);
    }

    private static Object[] typeRow(String name, int type, long precision, String prefix, String suffix, boolean caseSensitive) {
        return new Object[] {
            name, (long) type, precision, prefix, suffix, null, (long) DatabaseMetaData.typeNullable,
            caseSensitive ? 1L : 0L, (long) DatabaseMetaData.typePredNone, type == Types.BIGINT ? 0L : 1L,
            0L, 0L, name, 0L, 0L, null, null, 10L,
        };
    }

    @Override
    ResultSet empty(String method) throws SQLException {
        return AmbitResultSet.ofList(columns(method), List.of());
    }

    private static final String KEYS =
            "PKTABLE_CAT,PKTABLE_SCHEM,PKTABLE_NAME,PKCOLUMN_NAME,FKTABLE_CAT,FKTABLE_SCHEM,FKTABLE_NAME,FKCOLUMN_NAME,KEY_SEQ,UPDATE_RULE,DELETE_RULE,FK_NAME,PK_NAME,DEFERRABILITY";
    private static final String ROW_ID = "SCOPE,COLUMN_NAME,DATA_TYPE,TYPE_NAME,COLUMN_SIZE,BUFFER_LENGTH,DECIMAL_DIGITS,PSEUDO_COLUMN";

    /** The standard JDBC column names for each catalog question. */
    private static final Map<String, String> COLUMNS = Map.ofEntries(
            Map.entry("getCatalogs", "TABLE_CAT"),
            Map.entry("getSchemas", "TABLE_SCHEM,TABLE_CATALOG"),
            Map.entry("getTableTypes", "TABLE_TYPE"),
            Map.entry("getTables", "TABLE_CAT,TABLE_SCHEM,TABLE_NAME,TABLE_TYPE,REMARKS,TYPE_CAT,TYPE_SCHEM,TYPE_NAME,SELF_REFERENCING_COL_NAME,REF_GENERATION"),
            Map.entry("getColumns", "TABLE_CAT,TABLE_SCHEM,TABLE_NAME,COLUMN_NAME,DATA_TYPE,TYPE_NAME,COLUMN_SIZE,BUFFER_LENGTH,DECIMAL_DIGITS,NUM_PREC_RADIX,NULLABLE,REMARKS,COLUMN_DEF,SQL_DATA_TYPE,SQL_DATETIME_SUB,CHAR_OCTET_LENGTH,ORDINAL_POSITION,IS_NULLABLE,SCOPE_CATALOG,SCOPE_SCHEMA,SCOPE_TABLE,SOURCE_DATA_TYPE,IS_AUTOINCREMENT,IS_GENERATEDCOLUMN"),
            Map.entry("getPrimaryKeys", "TABLE_CAT,TABLE_SCHEM,TABLE_NAME,COLUMN_NAME,KEY_SEQ,PK_NAME"),
            Map.entry("getImportedKeys", KEYS),
            Map.entry("getExportedKeys", KEYS),
            Map.entry("getCrossReference", KEYS),
            Map.entry("getIndexInfo", "TABLE_CAT,TABLE_SCHEM,TABLE_NAME,NON_UNIQUE,INDEX_QUALIFIER,INDEX_NAME,TYPE,ORDINAL_POSITION,COLUMN_NAME,ASC_OR_DESC,CARDINALITY,PAGES,FILTER_CONDITION"),
            Map.entry("getProcedures", "PROCEDURE_CAT,PROCEDURE_SCHEM,PROCEDURE_NAME,RESERVED1,RESERVED2,RESERVED3,REMARKS,PROCEDURE_TYPE,SPECIFIC_NAME"),
            Map.entry("getProcedureColumns", "PROCEDURE_CAT,PROCEDURE_SCHEM,PROCEDURE_NAME,COLUMN_NAME,COLUMN_TYPE,DATA_TYPE,TYPE_NAME,PRECISION,LENGTH,SCALE,RADIX,NULLABLE,REMARKS,COLUMN_DEF,SQL_DATA_TYPE,SQL_DATETIME_SUB,CHAR_OCTET_LENGTH,ORDINAL_POSITION,IS_NULLABLE,SPECIFIC_NAME"),
            Map.entry("getFunctions", "FUNCTION_CAT,FUNCTION_SCHEM,FUNCTION_NAME,REMARKS,FUNCTION_TYPE,SPECIFIC_NAME"),
            Map.entry("getFunctionColumns", "FUNCTION_CAT,FUNCTION_SCHEM,FUNCTION_NAME,COLUMN_NAME,COLUMN_TYPE,DATA_TYPE,TYPE_NAME,PRECISION,LENGTH,SCALE,RADIX,NULLABLE,REMARKS,CHAR_OCTET_LENGTH,ORDINAL_POSITION,IS_NULLABLE,SPECIFIC_NAME"),
            Map.entry("getTypeInfo", "TYPE_NAME,DATA_TYPE,PRECISION,LITERAL_PREFIX,LITERAL_SUFFIX,CREATE_PARAMS,NULLABLE,CASE_SENSITIVE,SEARCHABLE,UNSIGNED_ATTRIBUTE,FIXED_PREC_SCALE,AUTO_INCREMENT,LOCAL_TYPE_NAME,MINIMUM_SCALE,MAXIMUM_SCALE,SQL_DATA_TYPE,SQL_DATETIME_SUB,NUM_PREC_RADIX"),
            Map.entry("getUDTs", "TYPE_CAT,TYPE_SCHEM,TYPE_NAME,CLASS_NAME,DATA_TYPE,REMARKS,BASE_TYPE"),
            Map.entry("getSuperTypes", "TYPE_CAT,TYPE_SCHEM,TYPE_NAME,SUPERTYPE_CAT,SUPERTYPE_SCHEM,SUPERTYPE_NAME"),
            Map.entry("getSuperTables", "TABLE_CAT,TABLE_SCHEM,TABLE_NAME,SUPERTABLE_NAME"),
            Map.entry("getAttributes", "TYPE_CAT,TYPE_SCHEM,TYPE_NAME,ATTR_NAME,DATA_TYPE,ATTR_TYPE_NAME,ATTR_SIZE,DECIMAL_DIGITS,NUM_PREC_RADIX,NULLABLE,REMARKS,ATTR_DEF,SQL_DATA_TYPE,SQL_DATETIME_SUB,CHAR_OCTET_LENGTH,ORDINAL_POSITION,IS_NULLABLE,SCOPE_CATALOG,SCOPE_SCHEMA,SCOPE_TABLE,SOURCE_DATA_TYPE"),
            Map.entry("getBestRowIdentifier", ROW_ID),
            Map.entry("getVersionColumns", ROW_ID),
            Map.entry("getColumnPrivileges", "TABLE_CAT,TABLE_SCHEM,TABLE_NAME,COLUMN_NAME,GRANTOR,GRANTEE,PRIVILEGE,IS_GRANTABLE"),
            Map.entry("getTablePrivileges", "TABLE_CAT,TABLE_SCHEM,TABLE_NAME,GRANTOR,GRANTEE,PRIVILEGE,IS_GRANTABLE"),
            Map.entry("getPseudoColumns", "TABLE_CAT,TABLE_SCHEM,TABLE_NAME,COLUMN_NAME,DATA_TYPE,COLUMN_SIZE,DECIMAL_DIGITS,NUM_PREC_RADIX,COLUMN_USAGE,REMARKS,CHAR_OCTET_LENGTH,IS_NULLABLE"),
            Map.entry("getClientInfoProperties", "NAME,MAX_LEN,DEFAULT_VALUE,DESCRIPTION"));

    /** Columns that hold numbers (or JDBC's numeric yes/no flags). */
    private static final Set<String> NUMERIC = Set.of(
            "DATA_TYPE", "COLUMN_SIZE", "BUFFER_LENGTH", "DECIMAL_DIGITS", "NUM_PREC_RADIX", "NULLABLE",
            "SQL_DATA_TYPE", "SQL_DATETIME_SUB", "CHAR_OCTET_LENGTH", "ORDINAL_POSITION", "SOURCE_DATA_TYPE",
            "KEY_SEQ", "UPDATE_RULE", "DELETE_RULE", "DEFERRABILITY", "TYPE", "CARDINALITY", "PAGES",
            "PROCEDURE_TYPE", "COLUMN_TYPE", "PRECISION", "LENGTH", "SCALE", "RADIX", "FUNCTION_TYPE",
            "SEARCHABLE", "MINIMUM_SCALE", "MAXIMUM_SCALE", "BASE_TYPE", "ATTR_SIZE", "SCOPE", "PSEUDO_COLUMN",
            "MAX_LEN", "NON_UNIQUE", "CASE_SENSITIVE", "UNSIGNED_ATTRIBUTE", "FIXED_PREC_SCALE", "AUTO_INCREMENT");

    private static List<Column> columns(String method) {
        String names = COLUMNS.getOrDefault(method, "VALUE");
        List<Column> cols = new ArrayList<>();
        for (String n : names.split(",")) {
            cols.add(new Column(n, NUMERIC.contains(n) ? Protocol.KIND_INT : Protocol.KIND_TEXT));
        }
        return cols;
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
