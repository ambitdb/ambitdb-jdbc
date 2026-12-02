package io.github.nirberko.ambitdb.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLInvalidAuthorizationSpecException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Protocol 1.1 through the driver, against a real server: two databases (acme and globex), two
 * users with tokens, and TLS with a self-signed certificate.
 */
class SecurityTest {
    static Path dir;
    static Path cert;
    static String nirToken;
    static String ciToken;
    static AmbitServer server;

    @BeforeAll
    static void start() throws Exception {
        dir = Files.createTempDirectory("ambitdb-jdbc-security");
        Path data = Files.createDirectories(dir.resolve("data"));
        Path company = AmbitServer.resource("company");
        for (String name : List.of("acme", "globex")) {
            AmbitServer.ambitdb("import", company.toString(), "--out", data.resolve(name + ".ambit").toString());
        }
        Path users = dir.resolve("users.toml");
        nirToken = AmbitServer.ambitdb("user", "add", users.toString(), "--name", "nir").trim();
        ciToken = AmbitServer.ambitdb("user", "add", users.toString(), "--name", "ci", "--database", "acme").trim();
        Path certs = dir.resolve("certs");
        AmbitServer.ambitdb("tls", "self-signed", "--out", certs.toString());
        cert = certs.resolve("cert.pem");
        server = AmbitServer.start(data, List.of(
                "--users", users.toString(),
                "--tls-cert", cert.toString(),
                "--tls-key", certs.resolve("key.pem").toString()));
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    static String url(String database, String extra) {
        // The certificate names localhost, so connect by that name for hostname checks.
        return "jdbc:ambitdb://localhost:" + server.port + "/" + database + "?tls=true&tlsCaFile=" + cert + extra;
    }

    static Properties login(String user, String token) {
        Properties p = new Properties();
        if (user != null) {
            p.setProperty("user", user);
        }
        if (token != null) {
            p.setProperty("password", token);
        }
        return p;
    }

    @Test
    void aUserWithATokenOverTls() throws SQLException {
        try (Connection c = DriverManager.getConnection(url("acme", ""), login("nir", nirToken));
                Statement s = c.createStatement()) {
            assertEquals("acme", c.getCatalog());
            assertEquals("nir", c.getMetaData().getUserName());
            assertTrue(c.isValid(2));
            ResultSet rs = s.executeQuery("reach from key");
            int n = 0;
            while (rs.next()) {
                n++;
            }
            assertEquals(4, n);

            List<String> dbs = new ArrayList<>();
            rs = s.executeQuery("databases");
            while (rs.next()) {
                dbs.add(rs.getString("name") + ":" + rs.getString("current"));
            }
            assertEquals(List.of("acme:yes", "globex:"), dbs);

            try (ResultSet cats = c.getMetaData().getCatalogs()) {
                assertTrue(cats.next());
                assertEquals("acme", cats.getString("TABLE_CAT"));
            }
        }
    }

    @Test
    void theUserNameIsOptionalButChecked() throws SQLException {
        try (Connection c = DriverManager.getConnection(url("globex", ""), login(null, nirToken))) {
            assertEquals("nir", c.getMetaData().getUserName());
        }
        SQLException e = assertThrows(SQLException.class,
                () -> DriverManager.getConnection(url("acme", ""), login("someone-else", nirToken)));
        assertInstanceOf(SQLInvalidAuthorizationSpecException.class, e);
        assertTrue(e.getMessage().contains("belongs to the user 'nir'"), e.getMessage());
    }

    @Test
    void wrongOrMissingTokensAreRefused() {
        SQLException wrong = assertThrows(SQLException.class,
                () -> DriverManager.getConnection(url("acme", ""), login("nir", "ambt_wrong")));
        assertEquals("28000", wrong.getSQLState());
        assertTrue(wrong.getMessage().contains("token is not valid"), wrong.getMessage());

        SQLException missing = assertThrows(SQLException.class,
                () -> DriverManager.getConnection(url("acme", ""), login(null, null)));
        assertEquals("28000", missing.getSQLState());
        assertTrue(missing.getMessage().contains("password field"), missing.getMessage());
    }

    @Test
    void usersOnlyOpenTheirDatabases() throws SQLException {
        try (Connection c = DriverManager.getConnection(url("acme", ""), login("ci", ciToken))) {
            assertEquals("acme", c.getCatalog());
        }
        SQLException e = assertThrows(SQLException.class,
                () -> DriverManager.getConnection(url("globex", ""), login("ci", ciToken)));
        assertEquals("28000", e.getSQLState());
        assertTrue(e.getMessage().contains("may not open the database 'globex'"), e.getMessage());
    }

    @Test
    void withoutADatabaseAUserStartsOnTheFirstOneTheyMayOpen() throws SQLException {
        try (Connection c = DriverManager.getConnection(url("", ""), login("nir", nirToken))) {
            assertEquals("acme", c.getCatalog());
        }
        // ci may open acme only: the tree shows only acme, and globex stays closed to it.
        try (Connection c = DriverManager.getConnection(url("", ""), login("ci", ciToken))) {
            assertEquals("acme", c.getCatalog());
            List<String> cats = new ArrayList<>();
            try (ResultSet rs = c.getMetaData().getCatalogs()) {
                while (rs.next()) {
                    cats.add(rs.getString("TABLE_CAT"));
                }
            }
            assertEquals(List.of("acme"), cats);
            SQLException e = assertThrows(SQLException.class, () -> c.setCatalog("globex"));
            assertEquals("28000", e.getSQLState());
            assertEquals("acme", c.getCatalog());
        }
    }

    @Test
    void theDatabaseMustExist() {
        SQLException missing = assertThrows(SQLException.class,
                () -> DriverManager.getConnection(url("initech", ""), login("nir", nirToken)));
        assertEquals("42704", missing.getSQLState());
    }

    @Test
    void plainConnectionsAndUntrustedCertificatesAreRefused() {
        SQLException plain = assertThrows(SQLException.class, () -> DriverManager.getConnection(
                "jdbc:ambitdb://localhost:" + server.port + "/acme", login("nir", nirToken)));
        assertTrue(plain.getMessage().contains("requires TLS") && plain.getMessage().contains("tls=true"), plain.getMessage());

        // Without tlsCaFile the Java runtime's trusted certificates apply, and a self-signed one is not among them.
        SQLException untrusted = assertThrows(SQLException.class, () -> DriverManager.getConnection(
                "jdbc:ambitdb://localhost:" + server.port + "/acme?tls=true", login("nir", nirToken)));
        assertEquals("08001", untrusted.getSQLState());
        assertTrue(untrusted.getMessage().contains("TLS"), untrusted.getMessage());
    }

    @Test
    void theCertificateMayNameTheIpAddress() throws SQLException {
        String byIp = "jdbc:ambitdb://127.0.0.1:" + server.port + "/acme?tls=true&tlsCaFile=" + cert;
        try (Connection c = DriverManager.getConnection(byIp, login("nir", nirToken))) {
            assertEquals("acme", c.getCatalog());
        }
    }

    @Test
    void theHostNameIsChecked() throws Exception {
        // A certificate for another host name: trusted, but not for "localhost".
        Path other = dir.resolve("other-certs");
        AmbitServer.ambitdb("tls", "self-signed", "--out", other.toString(), "--host", "db.example.com");
        Path otherCert = other.resolve("cert.pem");
        try (AmbitServer s = AmbitServer.start(dir.resolve("data").resolve("acme.ambit"), List.of(
                "--tls-cert", otherCert.toString(), "--tls-key", other.resolve("key.pem").toString()))) {
            String base = "jdbc:ambitdb://localhost:" + s.port + "/?tls=true&tlsCaFile=" + otherCert;
            SQLException e = assertThrows(SQLException.class, () -> DriverManager.getConnection(base));
            assertEquals("08001", e.getSQLState());
            try (Connection c = DriverManager.getConnection(base + "&tlsVerifyHostname=false")) {
                assertEquals("acme", c.getCatalog());
            }
        }
    }
}
