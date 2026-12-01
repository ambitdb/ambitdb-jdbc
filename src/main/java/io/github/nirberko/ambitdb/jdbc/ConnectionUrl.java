package io.github.nirberko.ambitdb.jdbc;

import io.github.nirberko.ambitdb.jdbc.wire.Protocol;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Properties;

/**
 * A connection URL: {@code jdbc:ambitdb://HOST[:PORT][/DATABASE][?name=value&...]}.
 *
 * <p>{@code jdbc:ambitdb:} alone means {@code localhost:7744} and the server's only database.
 * Settings can be in the URL or in the connection properties; a property wins over the same
 * setting in the URL. The token goes in {@code password}, as tools such as DataGrip send it.
 */
record ConnectionUrl(
        String url,
        String host,
        int port,
        String database,
        String user,
        String password,
        boolean tls,
        String tlsCaFile,
        boolean tlsVerifyHostname,
        int connectTimeoutMs,
        int socketTimeoutMs) {
    static final String PREFIX = "jdbc:ambitdb:";
    static final String DATABASE = "database";
    static final String USER = "user";
    static final String PASSWORD = "password";
    static final String TLS = "tls";
    static final String TLS_CA_FILE = "tlsCaFile";
    static final String TLS_VERIFY_HOSTNAME = "tlsVerifyHostname";
    static final String CONNECT_TIMEOUT = "connectTimeout";
    static final String SOCKET_TIMEOUT = "socketTimeout";
    static final int DEFAULT_CONNECT_TIMEOUT_MS = 10_000;

    static boolean accepts(String url) {
        return url != null && url.startsWith(PREFIX);
    }

    /** The URL without the password, for messages and {@code getURL()}. */
    @Override
    public String toString() {
        return url;
    }

    static ConnectionUrl parse(String url, Properties info) throws SQLException {
        String rest = url.substring(PREFIX.length());
        Properties settings = new Properties();
        String host = "localhost";
        int port = Protocol.DEFAULT_PORT;
        if (!rest.isEmpty()) {
            URI uri;
            try {
                uri = new URI("ambitdb:" + rest);
            } catch (URISyntaxException e) {
                throw bad(url, e.getReason());
            }
            if (!rest.startsWith("//")) {
                throw bad(url, "write it as jdbc:ambitdb://HOST:PORT/DATABASE");
            }
            if (uri.getHost() != null) {
                host = uri.getHost().startsWith("[") ? uri.getHost().substring(1, uri.getHost().length() - 1) : uri.getHost();
            } else if (uri.getRawAuthority() != null && !uri.getRawAuthority().isEmpty()) {
                throw bad(url, "the host is not valid");
            }
            if (uri.getPort() != -1) {
                port = uri.getPort();
            }
            String path = uri.getRawPath();
            if (path != null && path.length() > 1) {
                String name = path.substring(1);
                if (name.endsWith("/")) {
                    name = name.substring(0, name.length() - 1);
                }
                if (name.contains("/")) {
                    throw bad(url, "the part after the port is one database name, such as /acme");
                }
                settings.setProperty(DATABASE, decode(name));
            }
            if (uri.getRawQuery() != null) {
                for (String pair : uri.getRawQuery().split("&")) {
                    if (pair.isEmpty()) {
                        continue;
                    }
                    int eq = pair.indexOf('=');
                    String k = decode(eq < 0 ? pair : pair.substring(0, eq));
                    String v = decode(eq < 0 ? "" : pair.substring(eq + 1));
                    settings.setProperty(k, v);
                }
            }
        }
        if (info != null) {
            for (String k : info.stringPropertyNames()) {
                settings.setProperty(k, info.getProperty(k));
            }
        }
        return new ConnectionUrl(
                // A token in the URL is allowed, but never shown again.
                url.replaceAll("(?i)([?&]password=)[^&]*", "$1***"),
                host,
                port,
                settings.getProperty(DATABASE, "").trim(),
                blankToNull(settings.getProperty(USER)),
                blankToNull(settings.getProperty(PASSWORD)),
                flag(settings, TLS, false),
                blankToNull(settings.getProperty(TLS_CA_FILE)),
                flag(settings, TLS_VERIFY_HOSTNAME, true),
                millis(settings, CONNECT_TIMEOUT, DEFAULT_CONNECT_TIMEOUT_MS),
                millis(settings, SOCKET_TIMEOUT, 0));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static boolean flag(Properties p, String name, boolean fallback) throws SQLException {
        String v = p.getProperty(name);
        if (v == null || v.isBlank()) {
            return fallback;
        }
        switch (v.trim().toLowerCase(Locale.ROOT)) {
            case "true":
            case "yes":
            case "1":
            case "on":
                return true;
            case "false":
            case "no":
            case "0":
            case "off":
                return false;
            default:
                throw new SQLException(name + " must be true or false, not '" + v + "'", "08001");
        }
    }

    private static int millis(Properties p, String name, int fallback) throws SQLException {
        String v = p.getProperty(name);
        if (v == null || v.isBlank()) {
            return fallback;
        }
        try {
            int n = Integer.parseInt(v.trim());
            if (n < 0) {
                throw new NumberFormatException();
            }
            return n;
        } catch (NumberFormatException e) {
            throw new SQLException(name + " must be a whole number of milliseconds, not '" + v + "'", "08001");
        }
    }

    private static String decode(String s) {
        return URLDecoder.decode(s, StandardCharsets.UTF_8);
    }

    private static SQLException bad(String url, String why) {
        return new SQLException("'" + url + "' is not an AmbitDB URL: " + why, "08001");
    }
}
