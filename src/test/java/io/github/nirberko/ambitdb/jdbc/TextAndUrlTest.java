package io.github.nirberko.ambitdb.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class TextAndUrlTest {

    @Test
    void toolTextBecomesOneLine() throws SQLException {
        assertEquals("reach   from key    at 2026-11-10",
                QueryText.normalize("reach\n  from key -- the deploy key\n  at 2026-11-10;\n"));
        assertEquals("reach from \"a -- b\"", QueryText.normalize("reach from \"a -- b\""));
        assertEquals("reach from 'it''s -- fine'", QueryText.normalize("reach from 'it''s -- fine' -- comment"));
        assertEquals("", QueryText.normalize("-- only a comment\n;"));
        assertEquals("paths from a to b", QueryText.normalize("paths from a to b;;"));
        assertThrows(SQLException.class, () -> QueryText.normalize("reach from \"key"));
        assertThrows(SQLException.class, () -> QueryText.normalize("reach from \"line\nbreak\""));
    }

    @Test
    void questionMarksOutsideQuotesBecomeParameters() {
        QueryText.Placeholders p = QueryText.placeholders("reach from ? at ? why");
        assertEquals("reach from $1 at $2 why", p.text());
        assertEquals(2, p.count());
        p = QueryText.placeholders("reach from \"who?\" at ?");
        assertEquals("reach from \"who?\" at $1", p.text());
        assertEquals(1, p.count());
    }

    @Test
    void urls() throws SQLException {
        ConnectionUrl u = ConnectionUrl.parse("jdbc:ambitdb://db.example.com:9000", null);
        assertEquals("db.example.com", u.host());
        assertEquals(9000, u.port());
        assertEquals(10_000, u.connectTimeoutMs());

        u = ConnectionUrl.parse("jdbc:ambitdb:", null);
        assertEquals("localhost", u.host());
        assertEquals(7744, u.port());

        u = ConnectionUrl.parse("jdbc:ambitdb://[::1]/?connectTimeout=500&socketTimeout=2000", null);
        assertEquals("::1", u.host());
        assertEquals(7744, u.port());
        assertEquals(500, u.connectTimeoutMs());
        assertEquals(2000, u.socketTimeoutMs());

        Properties p = new Properties();
        p.setProperty("connectTimeout", "50");
        assertEquals(50, ConnectionUrl.parse("jdbc:ambitdb://h?connectTimeout=500", p).connectTimeoutMs());

        u = ConnectionUrl.parse("jdbc:ambitdb://h:1/acme?tls=true&tlsCaFile=/c.pem&password=ambt_secret", null);
        assertEquals("acme", u.database());
        assertTrue(u.tls());
        assertTrue(u.tlsVerifyHostname());
        assertEquals("/c.pem", u.tlsCaFile());
        assertEquals("ambt_secret", u.password());
        assertFalse(u.url().contains("ambt_secret"), "the token is never shown again: " + u.url());
        assertEquals("", ConnectionUrl.parse("jdbc:ambitdb://h", null).database());
        assertFalse(ConnectionUrl.parse("jdbc:ambitdb://h?tls=false&tlsVerifyHostname=no", null).tls());
        assertThrows(SQLException.class, () -> ConnectionUrl.parse("jdbc:ambitdb://h?tls=maybe", null));

        Properties login = new Properties();
        login.setProperty("user", "nir");
        login.setProperty("password", "ambt_x");
        login.setProperty("database", "globex");
        u = ConnectionUrl.parse("jdbc:ambitdb://h/acme", login);
        assertEquals("globex", u.database());
        assertEquals("nir", u.user());
        assertEquals("ambt_x", u.password());

        assertTrue(ConnectionUrl.accepts("jdbc:ambitdb://x"));
        assertFalse(ConnectionUrl.accepts("jdbc:postgresql://x"));
        assertThrows(SQLException.class, () -> ConnectionUrl.parse("jdbc:ambitdb://h/a/b", null));
        assertThrows(SQLException.class, () -> ConnectionUrl.parse("jdbc:ambitdb:h:1", null));
        assertThrows(SQLException.class, () -> ConnectionUrl.parse("jdbc:ambitdb://h?connectTimeout=soon", null));
    }

    @Test
    void theQueriesToolsSendOnTheirOwn() {
        assertTrue(ToolQueries.isSelectOne("select 1"));
        assertTrue(ToolQueries.isSelectOne("SELECT 1 AS x"));
        assertFalse(ToolQueries.isSelectOne("select 2"));

        assertEquals(new ToolQueries.Browse(null, false, "key", 501L), ToolQueries.browse("SELECT t.* FROM things.key t LIMIT 501"));
        assertEquals(new ToolQueries.Browse("acme", true, "member of", 501L),
                ToolQueries.browse("SELECT t.* FROM acme.connections.\"member of\" t LIMIT 501"));
        assertEquals(new ToolQueries.Browse(null, true, "say \"hi\"", null),
                ToolQueries.browse("select * from \"connections\".\"say \"\"hi\"\"\""));
        assertEquals(new ToolQueries.Browse(null, false, "person", 10L), ToolQueries.browse("select * from things.person limit 10"));
        assertEquals("list connections $1 limit 501", ToolQueries.browse("SELECT t.* FROM connections.uses t LIMIT 501").query());

        // Catalog prefixes, quoted or not, name the database to browse.
        assertEquals(new ToolQueries.Browse("acme", true, "member of", null),
                ToolQueries.browse("SELECT * FROM acme.things.\"member of\"".replace("things", "connections")));
        assertEquals(new ToolQueries.Browse("acme", false, "key", 501L),
                ToolQueries.browse("SELECT t.* FROM \"acme\".\"things\".\"key\" t LIMIT 501"));
        assertEquals(new ToolQueries.Browse("my-db", false, "key", null), ToolQueries.browse("select * from my-db.things.key"));
        assertEquals(new ToolQueries.Browse("odd \"db\"", false, "key", null),
                ToolQueries.browse("select * from \"odd \"\"db\"\"\".things.key"));
        assertEquals(new ToolQueries.Browse("prod.eu", false, "key", null), ToolQueries.browse("select * from prod.eu.things.key"));

        // What tools send to sort, filter, count or page a grid gets a clear reason, not "unknown command".
        assertTrue(ToolQueries.unsupported("SELECT t.* FROM things.key t ORDER BY t.name LIMIT 501").contains("sort or filter"));
        assertTrue(ToolQueries.unsupported("SELECT t.* FROM things.key t WHERE t.id = 'k1'").contains("sort or filter"));
        assertTrue(ToolQueries.unsupported("SELECT COUNT(*) FROM things.key t").contains("count"));
        assertTrue(ToolQueries.unsupported("SELECT t.* FROM things.key t LIMIT 501 OFFSET 500").contains("first row"));
        assertTrue(ToolQueries.unsupported("SELECT id FROM \"acme\".connections.uses").contains("list"));
        assertEquals(null, ToolQueries.unsupported("SELECT * FROM users"));
        assertEquals(null, ToolQueries.unsupported("reach from key"));

        // Not a browse: other tables, other columns, anything more.
        assertEquals(null, ToolQueries.browse("SELECT t.* FROM users t"));
        assertEquals(null, ToolQueries.browse("SELECT id FROM things.key"));
        assertEquals(null, ToolQueries.browse("SELECT * FROM things.key WHERE id = 'x'"));
        assertEquals(null, ToolQueries.browse("reach from key"));
    }
}
