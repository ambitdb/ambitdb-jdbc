package io.github.nirberko.ambitdb.jdbc;

/**
 * The name patterns of {@link java.sql.DatabaseMetaData}: {@code %} matches any run of
 * characters, {@code _} any one character, and {@code \} makes the next character plain. A null
 * pattern matches everything.
 */
final class Like {
    private Like() {}

    static boolean matches(String pattern, String text) {
        if (pattern == null) {
            return true;
        }
        return match(pattern, 0, text, 0);
    }

    private static boolean match(String p, int pi, String t, int ti) {
        while (pi < p.length()) {
            char c = p.charAt(pi);
            if (c == '%') {
                // Try every split; patterns and names here are short.
                for (int k = ti; k <= t.length(); k++) {
                    if (match(p, pi + 1, t, k)) {
                        return true;
                    }
                }
                return false;
            }
            if (ti >= t.length()) {
                return false;
            }
            if (c == '\\' && pi + 1 < p.length()) {
                if (p.charAt(pi + 1) != t.charAt(ti)) {
                    return false;
                }
                pi += 2;
            } else if (c == '_' || c == t.charAt(ti)) {
                pi++;
            } else {
                return false;
            }
            ti++;
        }
        return ti == t.length();
    }
}
