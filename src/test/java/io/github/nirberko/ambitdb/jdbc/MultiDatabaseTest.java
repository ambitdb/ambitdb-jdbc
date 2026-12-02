package io.github.nirberko.ambitdb.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * One connection, every database: a server with two different databases, acme (the example
 * company) and globex (a generated one), and a URL that names none of them.
 */
class MultiDatabaseTest {
    static AmbitServer server;
    static long globexPeople;

    @BeforeAll
    static void start() throws Exception {
        Path data = Files.createDirectories(Files.createTempDirectory("ambitdb-jdbc-multi").resolve("data"));
        AmbitServer.ambitdb("import", AmbitServer.resource("company").toString(), "--out", data.resolve("acme.ambit").toString());
        Path generated = AmbitServer.generate(40);
        AmbitServer.ambitdb("import", generated.toString(), "--out", data.resolve("globex.ambit").toString());
        globexPeople = Files.readAllLines(generated.resolve("nodes.csv")).stream().filter(l -> l.contains(",person,")).count();
        server = AmbitServer.start(data, List.of());
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    static Connection connect() throws SQLException {
        return DriverManager.getConnection(server.url());
    }

    static List<String> column(ResultSet rs, String... names) throws SQLException {
        List<String> out = new ArrayList<>();
        while (rs.next()) {
            List<String> parts = new ArrayList<>();
            for (String n : names) {
                parts.add(rs.getString(n));
            }
            out.add(String.join("/", parts));
        }
        rs.close();
        return out;
    }

    @Test
    void aUrlWithoutADatabaseStartsOnTheFirstAndListsThemAll() throws SQLException {
        try (Connection c = connect()) {
            assertEquals("acme", c.getCatalog());
            DatabaseMetaData md = c.getMetaData();
            assertEquals(List.of("acme", "globex"), column(md.getCatalogs(), "TABLE_CAT"));
            assertTrue(md.isCatalogAtStart());
            assertEquals(".", md.getCatalogSeparator());
            assertEquals("database", md.getCatalogTerm());
        }
    }

    @Test
    void theTreeCoversEveryDatabase() throws SQLException {
        try (Connection c = connect()) {
            DatabaseMetaData md = c.getMetaData();
            assertEquals(List.of("acme/connections", "acme/things", "globex/connections", "globex/things"),
                    column(md.getSchemas(), "TABLE_CATALOG", "TABLE_SCHEM"));
            assertEquals(List.of("globex/connections", "globex/things"),
                    column(md.getSchemas("globex", null), "TABLE_CATALOG", "TABLE_SCHEM"));

            List<String> all = column(md.getTables(null, "things", "%", null), "TABLE_CAT", "TABLE_NAME", "REMARKS");
            assertTrue(all.contains("acme/key/1 thing"), all.toString());
            assertTrue(all.contains("globex/person/" + globexPeople + " things"), all.toString());

            List<String> globex = column(md.getTables("globex", "%", "%", null), "TABLE_CAT");
            assertFalse(globex.isEmpty());
            assertTrue(globex.stream().allMatch("globex"::equals), globex.toString());
            assertEquals(List.of(), column(md.getTables("initech", "%", "%", null), "TABLE_CAT"));

            assertEquals(List.of("id", "name"), column(md.getColumns("globex", "things", "person", "%"), "COLUMN_NAME"));
            // The tree never moved the connection.
            assertEquals("acme", c.getCatalog());
        }
    }

    static long things(Statement s, String type) throws SQLException {
        try (ResultSet rs = s.executeQuery("stats")) {
            while (rs.next()) {
                if (type.equals(rs.getString(2))) {
                    return rs.getLong(3);
                }
            }
        }
        return 0;
    }

    @Test
    void setCatalogMovesTheQueriesToAnotherDatabase() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            assertEquals(2, things(s, "person"));
            c.setCatalog("globex");
            assertEquals("globex", c.getCatalog());
            assertEquals(globexPeople, things(s, "person"));
            c.setCatalog("acme");
            assertEquals(2, things(s, "person"));
            c.setCatalog("");  // no change
            assertEquals("acme", c.getCatalog());

            SQLException e = assertThrows(SQLException.class, () -> c.setCatalog("initech"));
            assertEquals("42704", e.getSQLState());
            assertEquals("acme", c.getCatalog());
        }
    }

    @Test
    void aResultSetKeepsReadingFromItsOwnDatabase() throws SQLException {
        try (Connection c = connect(); Statement acme = c.createStatement(); Statement globex = c.createStatement()) {
            ResultSet pairs = acme.executeQuery("pairs");
            assertTrue(pairs.next());
            c.setCatalog("globex");
            assertEquals(globexPeople, things(globex, "person"));
            int n = 1;
            while (pairs.next()) {
                n++;
            }
            assertFalse(pairs.isClosed() && n == 1);
            assertTrue(n > 1, "acme's pairs were read to the end: " + n);
        }
    }

    @Test
    void browsingATreeEntryRunsOnItsDatabase() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            ResultSet rs = s.executeQuery("SELECT t.* FROM globex.things.person t LIMIT 501");
            int n = 0;
            while (rs.next()) {
                n++;
            }
            assertEquals(globexPeople, n);
            assertEquals("acme", c.getCatalog());

            rs = s.executeQuery("SELECT t.* FROM acme.things.person t LIMIT 501");
            n = 0;
            while (rs.next()) {
                n++;
            }
            assertEquals(2, n);
        }
    }
}
