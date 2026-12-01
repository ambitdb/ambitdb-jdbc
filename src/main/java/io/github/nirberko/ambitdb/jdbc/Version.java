package io.github.nirberko.ambitdb.jdbc;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/** The driver's version, filled in by the build from {@code build.gradle.kts}. */
final class Version {
    private Version() {}

    static final String TEXT = load();
    static final int MAJOR = part(0);
    static final int MINOR = part(1);

    private static String load() {
        try (InputStream in = Version.class.getResourceAsStream("version.properties")) {
            Properties p = new Properties();
            if (in != null) {
                p.load(in);
            }
            return p.getProperty("version", "0.0.0");
        } catch (IOException e) {
            return "0.0.0";
        }
    }

    private static int part(int i) {
        String[] parts = TEXT.split("[.-]");
        try {
            return i < parts.length ? Integer.parseInt(parts[i]) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
