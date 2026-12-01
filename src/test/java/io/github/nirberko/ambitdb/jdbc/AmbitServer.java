package io.github.nirberko.ambitdb.jdbc;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A real {@code ambitdb serve DB --listen} process for the integration tests, on a free port.
 *
 * <p>The binary comes from the {@code AMBITDB_BIN} environment variable, or else from a sibling
 * checkout of AmbitDB built with {@code cargo build --release}.
 */
final class AmbitServer implements AutoCloseable {
    private static final Pattern LISTENING = Pattern.compile("listening on (\\S+):(\\d+):");

    private final Process process;
    final String host;
    final int port;

    private AmbitServer(Process process, String host, int port) {
        this.process = process;
        this.host = host;
        this.port = port;
    }

    String url() {
        return "jdbc:ambitdb://" + host + ":" + port;
    }

    /** The example company shipped with the tests, served with its rule file. */
    static AmbitServer company() throws IOException, InterruptedException {
        Path dir = resource("company");
        return start(dir, dir.resolve("rules.toml"));
    }

    static AmbitServer start(Path data, Path rules) throws IOException, InterruptedException {
        return start(data, rules == null ? List.of() : List.of("--rules", rules.toString()));
    }

    /** A server with extra `serve` options, such as --users or --tls-cert. */
    static AmbitServer start(Path data, List<String> extra) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(List.of(binary().toString(), "serve", data.toString(), "--listen", "127.0.0.1:0"));
        cmd.addAll(extra);
        Process p = new ProcessBuilder(cmd).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        BufferedReader err = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8));
        String line;
        StringBuilder seen = new StringBuilder();
        while ((line = err.readLine()) != null) {
            Matcher m = LISTENING.matcher(line);
            if (m.find()) {
                // Keep draining the server's log so it never blocks on a full pipe.
                Thread drain = new Thread(() -> {
                    try {
                        while (err.readLine() != null) {
                            // dropped
                        }
                    } catch (IOException ignored) {
                        // the server stopped
                    }
                });
                drain.setDaemon(true);
                drain.start();
                return new AmbitServer(p, m.group(1), Integer.parseInt(m.group(2)));
            }
            seen.append(line).append('\n');
        }
        p.waitFor(5, TimeUnit.SECONDS);
        throw new IllegalStateException("ambitdb serve did not start:\n" + seen);
    }

    /** Runs an ambitdb command and returns what it printed on standard output. */
    static String ambitdb(String... args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(List.of(binary().toString()));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String err = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) {
            throw new IllegalStateException("ambitdb " + String.join(" ", args) + " failed:\n" + err);
        }
        return out;
    }

    /** Makes a generated company with `ambitdb generate` into a fresh folder. */
    static Path generate(int people) throws IOException, InterruptedException {
        Path dir = Files.createTempDirectory("ambitdb-jdbc-gen");
        Process p = new ProcessBuilder(binary().toString(), "generate", dir.toString(), "--people", String.valueOf(people))
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
        if (p.waitFor() != 0) {
            throw new IllegalStateException("ambitdb generate failed");
        }
        return dir;
    }

    static Path resource(String name) {
        try {
            return Paths.get(AmbitServer.class.getClassLoader().getResource(name).toURI());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Path binary() {
        String env = System.getenv("AMBITDB_BIN");
        if (env != null && !env.isBlank()) {
            return Paths.get(env);
        }
        for (String sibling : List.of("../ambitdb/target/release/ambitdb", "../clewdb/target/release/ambitdb")) {
            File f = new File(sibling);
            if (f.canExecute()) {
                return f.toPath().toAbsolutePath();
            }
        }
        throw new IllegalStateException(
                "set AMBITDB_BIN to the ambitdb binary (build it with `cargo build --release` in the AmbitDB repo)");
    }

    @Override
    public void close() {
        process.destroy();
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }
}
