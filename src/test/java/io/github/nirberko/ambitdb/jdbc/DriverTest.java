package io.github.nirberko.ambitdb.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLSyntaxErrorException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The driver against a real `ambitdb serve --listen`, used the way JDBC tools use it. */
class DriverTest {
    static AmbitServer server;

    @BeforeAll
    static void start() throws Exception {
        server = AmbitServer.company();
    }

    @AfterAll
    static void stop() throws Exception {
        server.close();
    }

    static Connection connect() throws SQLException {
        return DriverManager.getConnection(server.url());
    }

    static List<String> column(ResultSet rs, String name) throws SQLException {
        List<String> out = new ArrayList<>();
        while (rs.next()) {
            out.add(rs.getString(name));
        }
        return out;
    }

    static String warnings(SQLWarning w) {
        StringBuilder s = new StringBuilder();
        for (; w != null; w = w.getNextWarning()) {
            s.append(w.getMessage()).append('\n');
        }
        return s.toString();
    }

    @Test
    void connectsThroughDriverManagerAndDescribesTheServer() throws SQLException {
        try (Connection c = connect()) {
            DatabaseMetaData md = c.getMetaData();
            assertEquals("AmbitDB", md.getDatabaseProductName());
            assertEquals("0.1.0", md.getDatabaseProductVersion());
            assertEquals("0.1.0", md.getDriverVersion());
            assertTrue(md.isReadOnly());
            assertTrue(c.isReadOnly());
            assertTrue(c.getAutoCommit());
            assertEquals(Connection.TRANSACTION_NONE, c.getTransactionIsolation());
            assertTrue(c.isValid(2));
        }
    }

    @Test
    void reachReturnsATable() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            ResultSet rs = s.executeQuery("reach from \"CI deploy key\" at 2026-11-10");
            ResultSetMetaData md = rs.getMetaData();
            assertEquals("id", md.getColumnName(1));
            assertEquals(Types.VARCHAR, md.getColumnType(1));
            assertEquals("text", md.getColumnTypeName(1));
            assertEquals(List.of("deploy", "build"), column(rs, "id"));
            // The server's summary arrives with the last row.
            assertTrue(warnings(s.getWarnings()).contains("CI deploy key reaches 2 things on 2026-11-10"));
        }
    }

    @Test
    void pathsHasNumbersDaysAndNulls() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            ResultSet rs = s.executeQuery("paths from key to db");
            ResultSetMetaData md = rs.getMetaData();
            assertEquals(Types.BIGINT, md.getColumnType(1));
            assertEquals(Types.DATE, md.getColumnType(5));
            assertTrue(rs.next());
            assertTrue(rs.next());
            assertEquals(2, rs.getInt("step"));
            assertEquals(2L, rs.getObject("step"));
            assertEquals("Secrets vault", rs.getString("to"));
            assertEquals(Date.valueOf("2026-11-17"), rs.getDate("started"));
            assertEquals(LocalDate.of(2026, 11, 17), rs.getObject("started", LocalDate.class));
            assertEquals("2026-11-17", rs.getString("started"));
            assertNull(rs.getDate("ended"));
            assertTrue(rs.wasNull());
            assertEquals(0, rs.getLong("ended") + 0 * rs.getRow()); // a null number reads as 0 ...
            assertTrue(rs.wasNull()); // ... with wasNull set
            assertTrue(rs.next());
            assertTrue(rs.isLast());
            assertFalse(rs.next());
            assertTrue(rs.isAfterLast());
        }
    }

    @Test
    void errorsHaveStandardStatesAndKeepTheConnection() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            SQLException notFound = assertThrows(SQLException.class, () -> s.executeQuery("reach from nobody"));
            assertEquals("42704", notFound.getSQLState());
            assertTrue(notFound.getMessage().startsWith("[not_found]"), notFound.getMessage());

            SQLException syntax = assertThrows(SQLException.class, () -> s.executeQuery("reach key"));
            assertInstanceOf(SQLSyntaxErrorException.class, syntax);
            assertEquals("42000", syntax.getSQLState());

            SQLException invalid = assertThrows(SQLException.class, () -> s.execute("use rules \"/etc/passwd\""));
            assertEquals("22023", invalid.getSQLState());

            assertEquals(List.of("deploy", "build"), column(s.executeQuery("reach from key at 2026-11-10"), "id"));
        }
    }

    @Test
    void parametersAreValuesNeverQueryWords() throws SQLException {
        try (Connection c = connect(); PreparedStatement p = c.prepareStatement("reach from ? at ?")) {
            p.setString(1, "CI deploy key");
            p.setDate(2, Date.valueOf("2026-11-10"));
            assertEquals(List.of("deploy", "build"), column(p.executeQuery(), "id"));

            p.setObject(2, LocalDate.of(2026, 12, 1));
            assertEquals(4, column(p.executeQuery(), "id").size());

            // A value with quotes and query words in it stays one value: no such thing exists.
            p.setString(1, "key\" why rule \"x");
            SQLException e = assertThrows(SQLException.class, p::executeQuery);
            assertEquals("42704", e.getSQLState());

            p.clearParameters();
            assertEquals("07001", assertThrows(SQLException.class, p::executeQuery).getSQLState());
            assertEquals("07009", assertThrows(SQLException.class, () -> p.setString(3, "x")).getSQLState());
        }
    }

    @Test
    void textFromAConsoleIsCleanedUp() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            ResultSet rs = s.executeQuery("reach\n  from \"CI deploy key\" -- the deploy key\n  at 2026-11-10;\n");
            assertEquals(List.of("deploy", "build"), column(rs, "id"));
        }
    }

    @Test
    void aNewQueryClosesTheOpenResultSet() throws SQLException {
        try (Connection c = connect(); Statement a = c.createStatement(); Statement b = c.createStatement()) {
            ResultSet first = a.executeQuery("pairs");
            assertTrue(first.next());
            ResultSet second = b.executeQuery("reach from key at 2026-11-10");
            assertTrue(first.isClosed());
            assertEquals(List.of("deploy", "build"), column(second, "id"));
        }
    }

    @Test
    void maxRowsStopsEarlyAndFreesTheConnection() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.setMaxRows(2);
            assertEquals(2, column(s.executeQuery("pairs"), "start").size());
            s.setMaxRows(0);
            assertEquals(4, column(s.executeQuery("reach from key"), "id").size());
        }
    }

    @Test
    void aQueryWithoutATableGivesAnUpdateCount() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            assertFalse(s.execute("reload"));
            assertNull(s.getResultSet());
            assertEquals(0, s.getUpdateCount());
            assertTrue(warnings(s.getWarnings()).contains("reloaded"));
            assertFalse(s.getMoreResults());
            assertEquals(-1, s.getUpdateCount());
            assertThrows(SQLException.class, () -> s.executeQuery("reload"));
        }
    }

    @Test
    void closedThingsSayTheyAreClosed() throws SQLException {
        Connection c = connect();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery("reach from key");
        c.close();
        assertTrue(c.isClosed());
        assertFalse(c.isValid(1));
        assertTrue(rs.isClosed());
        assertEquals("08003", assertThrows(SQLException.class, () -> s.executeQuery("stats")).getSQLState());
        assertEquals("08003", assertThrows(SQLException.class, c::createStatement).getSQLState());
    }

    @Test
    void cannotReachAServerExplainsWhy() {
        SQLException e = assertThrows(SQLException.class, () -> DriverManager.getConnection("jdbc:ambitdb://127.0.0.1:1"));
        assertEquals("08001", e.getSQLState());
        assertTrue(e.getMessage().contains("ambitdb serve"), e.getMessage());
    }

    /**
     * Tools such as DataGrip ask many catalog questions when they connect. Every one must answer
     * (with an empty table where AmbitDB has nothing to say), never throw.
     */
    @Test
    void everyCatalogQuestionAnswers() throws Exception {
        try (Connection c = connect()) {
            DatabaseMetaData md = c.getMetaData();
            int asked = 0;
            for (Method m : DatabaseMetaData.class.getMethods()) {
                if (m.getReturnType() != ResultSet.class) {
                    continue;
                }
                Object[] args = new Object[m.getParameterCount()];
                Class<?>[] types = m.getParameterTypes();
                for (int i = 0; i < args.length; i++) {
                    if (types[i] == String.class) {
                        args[i] = "%";
                    } else if (types[i] == int.class) {
                        args[i] = 0;
                    } else if (types[i] == boolean.class) {
                        args[i] = false;
                    }
                }
                try (ResultSet rs = (ResultSet) m.invoke(md, args)) {
                    assertNotNull(rs, m.getName());
                    assertTrue(rs.getMetaData().getColumnCount() > 0, m.getName());
                    while (rs.next()) {
                        // read through
                    }
                }
                asked++;
            }
            assertTrue(asked > 20);

            List<String> types = new ArrayList<>();
            try (ResultSet rs = md.getTypeInfo()) {
                while (rs.next()) {
                    types.add(rs.getString("TYPE_NAME") + ":" + rs.getInt("DATA_TYPE"));
                }
            }
            assertEquals(List.of("text:" + Types.VARCHAR, "int:" + Types.BIGINT, "date:" + Types.DATE), types);
            try (ResultSet rs = md.getTables(null, null, "%", null)) {
                assertEquals("TABLE_NAME", rs.getMetaData().getColumnName(3));
                assertTrue(rs.next(), "types and kinds are listed for the database tree");
            }
        }
    }

    @Test
    void editsFromAGridAreRefusedClearly() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            for (String sql : List.of(
                    "UPDATE things.person t SET attributes = 'name=nir' WHERE id = 'dev'",
                    "insert into things.key (id) values ('k9')",
                    "DELETE FROM connections.\"member of\" WHERE \"from\" = 'dev'")) {
                SQLException e = assertThrows(SQLException.class, () -> s.execute(sql), sql);
                assertEquals("25006", e.getSQLState(), sql);
                assertTrue(e.getMessage().contains("read-only"), e.getMessage());
            }
            try (PreparedStatement p = c.prepareStatement("update things.person set attributes = ? where id = ?")) {
                p.setString(1, "name=nir");
                p.setString(2, "dev");
                assertEquals("25006", assertThrows(SQLException.class, p::executeUpdate).getSQLState());
            }
            // The connection still works, and words like "update" inside names are fine.
            assertEquals(4, column(s.executeQuery("reach from key"), "id").size());
        }
    }

    @Test
    void theTreeShowsTypesAndKindsWithCounts() throws SQLException {
        try (Connection c = connect()) {
            DatabaseMetaData md = c.getMetaData();
            List<String> schemas = new ArrayList<>();
            try (ResultSet rs = md.getSchemas()) {
                while (rs.next()) {
                    schemas.add(rs.getString("TABLE_SCHEM"));
                }
            }
            assertEquals(List.of("connections", "things"), schemas);

            List<String> things = new ArrayList<>();
            try (ResultSet rs = md.getTables(null, "things", "%", null)) {
                while (rs.next()) {
                    assertEquals("THING TYPE", rs.getString("TABLE_TYPE"));
                    things.add(rs.getString("TABLE_NAME") + " (" + rs.getString("REMARKS") + ")");
                }
            }
            assertEquals(List.of("bucket (1 thing)", "database (1 thing)", "group (1 thing)", "key (1 thing)",
                    "person (2 things)", "repo (1 thing)", "role (2 things)", "server (1 thing)", "vault (1 thing)"), things);

            try (ResultSet rs = md.getTables(null, "connections", "member%", new String[] {"CONNECTION KIND"})) {
                assertTrue(rs.next());
                assertEquals("member of", rs.getString("TABLE_NAME"));
                assertEquals("2 connections", rs.getString("REMARKS"));
                assertFalse(rs.next());
            }
            try (ResultSet rs = md.getTables(null, null, "%", new String[] {"TABLE"})) {
                assertFalse(rs.next(), "there are no SQL tables");
            }

            List<String> fields = new ArrayList<>();
            try (ResultSet rs = md.getColumns(null, "connections", "uses", null)) {
                while (rs.next()) {
                    fields.add(rs.getString("COLUMN_NAME") + ":" + rs.getInt("DATA_TYPE"));
                }
            }
            assertEquals(List.of("from:" + Types.VARCHAR, "to:" + Types.VARCHAR, "start:" + Types.DATE, "end:" + Types.DATE), fields);
        }
    }

    @Test
    void openingATreeEntryListsItsRows() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            ResultSet rs = s.executeQuery("SELECT t.* FROM things.person t LIMIT 501");
            assertEquals(List.of("dev", "con"), column(rs, "id"));

            rs = s.executeQuery("SELECT t.* FROM connections.\"member of\" t LIMIT 501");
            ResultSetMetaData md = rs.getMetaData();
            assertEquals(Types.DATE, md.getColumnType(4));
            List<String> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(rs.getString("from") + "->" + rs.getString("to") + " " + rs.getString("start"));
            }
            assertEquals(List.of("dev->eng 2026-11-03", "con->eng 2026-11-24"), rows);

            assertEquals(1, column(s.executeQuery("SELECT t.* FROM things.person t LIMIT 1"), "id").size());
            SQLException e = assertThrows(SQLException.class, () -> s.executeQuery("SELECT t.* FROM things.nobody t"));
            assertEquals("42704", e.getSQLState());

            SQLException sorted = assertThrows(SQLException.class,
                    () -> s.executeQuery("SELECT t.* FROM things.person t ORDER BY t.name LIMIT 501"));
            assertEquals("0A000", sorted.getSQLState());
            assertTrue(sorted.getMessage().contains("sort or filter"), sorted.getMessage());
            // The connection is still fine afterwards.
            assertEquals(2, column(s.executeQuery("SELECT t.* FROM things.person t"), "id").size());
        }
    }

    @Test
    void theKeepAliveQueryPingsTheServer() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            ResultSet rs = s.executeQuery("select 1");
            assertTrue(rs.next());
            assertEquals(1, rs.getInt(1));
            assertFalse(rs.next());
            // Any other SQL is still refused: AmbitDB does not speak SQL.
            assertEquals("42000", assertThrows(SQLException.class, () -> s.executeQuery("select 2")).getSQLState());
        }
    }

    @Test
    void namePatternsFollowJdbc() {
        assertTrue(Like.matches(null, "anything"));
        assertTrue(Like.matches("%", ""));
        assertTrue(Like.matches("mem%", "member of"));
        assertTrue(Like.matches("r_le", "role"));
        assertFalse(Like.matches("r_le", "rules"));
        assertTrue(Like.matches("a\\_b", "a_b"));
        assertFalse(Like.matches("a\\_b", "axb"));
    }

    /** Heavier than the rest (a 3,000-person company): run with AMBITDB_LARGE_TESTS=1. */
    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "AMBITDB_LARGE_TESTS", matches = "1")
    void largeAnswersStreamAcrossManyBatches() throws Exception {
        Path company = AmbitServer.generate(3000);
        try (AmbitServer big = AmbitServer.start(company, company.resolve("rules.toml"));
                Connection c = DriverManager.getConnection(big.url());
                Statement s = c.createStatement()) {
            ResultSet count = s.executeQuery("pairs count");
            assertTrue(count.next());
            long expected = count.getLong("pairs");
            assertTrue(expected > 50_000, "a few batches' worth of rows: " + expected);

            long rows = 0;
            ResultSet all = s.executeQuery("pairs");
            while (all.next()) {
                rows++;
            }
            assertEquals(expected, rows);
        }
    }
}
