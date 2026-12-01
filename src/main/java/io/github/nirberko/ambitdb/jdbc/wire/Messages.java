package io.github.nirberko.ambitdb.jdbc.wire;

/** The server messages a client reads, as plain values. */
public final class Messages {
    private Messages() {}

    /** One framed message: its type byte and body (section 2). */
    public record Frame(byte type, byte[] body) {}

    /**
     * {@code Welcome} (section 4.3). {@code database} and {@code user} were added in protocol
     * 1.1; from a 1.0 server they are {@code null}.
     */
    public record Welcome(
            int minor, String server, long things, long connections, String rules, String warning,
            String database, String user) {
        public static Welcome read(byte[] body) throws ProtocolException {
            BodyReader r = new BodyReader(body);
            int minor = r.u16();
            String server = r.str();
            long things = r.u64();
            long connections = r.u64();
            String rules = r.optStr();
            String warning = r.optStr();
            // The minor version both sides agreed on says which fields follow. Anything after the
            // fields of that version belongs to a newer one and is skipped (section 9).
            String database = minor >= 1 ? r.str() : null;
            String user = minor >= 1 ? r.optStr() : null;
            return new Welcome(minor, server, things, connections, rules, warning, database, user);
        }
    }

    /** One column of an answer (section 5.2): its name and kind ({@link Protocol#KIND_TEXT} ...). */
    public record Column(String name, int kind) {}

    /** {@code Done} (section 5.2). */
    public record Done(long id, long rows, String note, double serverMs) {
        public static Done read(byte[] body) throws ProtocolException {
            BodyReader r = new BodyReader(body);
            return new Done(r.u32(), r.u64(), r.optStr(), r.f64());
        }
    }

    /** {@code Error} (section 7). */
    public static ServerException error(byte[] body) throws ProtocolException {
        BodyReader r = new BodyReader(body);
        return new ServerException(r.u32(), r.str(), r.str());
    }
}
