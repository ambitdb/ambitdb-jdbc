package io.github.nirberko.ambitdb.jdbc;

import java.sql.SQLException;

/**
 * Turns text from a SQL tool into one line of the AmbitDB query language.
 *
 * <p>Tools send what the user typed: several lines, {@code --} comments, a trailing {@code ;}.
 * The protocol wants one line (section 5.1), so comments are removed and line breaks become
 * spaces. Quotes are respected throughout: a {@code --} or {@code ?} inside quotes is text.
 */
final class QueryText {
    private QueryText() {}

    /** One line, without comments or a trailing semicolon. */
    static String normalize(String sql) throws SQLException {
        StringBuilder out = new StringBuilder(sql.length());
        char quote = 0;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (quote != 0) {
                if (c == '\n' || c == '\r') {
                    throw new SQLException("a quoted name runs over a line break", "42000");
                }
                out.append(c);
                if (c == quote) {
                    quote = 0; // a doubled quote closes and reopens, which leaves the text intact
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
                out.append(c);
            } else if (c == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') {
                while (i < sql.length() && sql.charAt(i) != '\n') {
                    i++;
                }
                out.append(' ');
            } else if (c == '\n' || c == '\r' || c == '\t') {
                out.append(' ');
            } else {
                out.append(c);
            }
        }
        if (quote != 0) {
            throw new SQLException("a quote (" + quote + ") is not closed", "42000");
        }
        String s = out.toString().trim();
        while (s.endsWith(";")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        return s;
    }

    /**
     * Replaces each JDBC {@code ?} outside quotes with {@code $1}, {@code $2}, ... (section 5.1).
     *
     * @return the text and the number of placeholders
     */
    static Placeholders placeholders(String line) {
        StringBuilder out = new StringBuilder(line.length() + 8);
        char quote = 0;
        int n = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
                out.append(c);
            } else if (c == '"' || c == '\'') {
                quote = c;
                out.append(c);
            } else if (c == '?') {
                out.append('$').append(++n);
            } else {
                out.append(c);
            }
        }
        return new Placeholders(out.toString(), n);
    }

    record Placeholders(String text, int count) {}
}
