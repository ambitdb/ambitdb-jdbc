package io.github.nirberko.ambitdb.jdbc.wire;

import io.github.nirberko.ambitdb.jdbc.wire.Messages.Column;
import io.github.nirberko.ambitdb.jdbc.wire.Messages.Done;
import io.github.nirberko.ambitdb.jdbc.wire.Messages.Frame;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The answer to one query (section 5.2), read as it arrives: {@code Columns, Rows*, Done}, or
 * just {@code Done}, or an {@code Error} at any point.
 *
 * <p>Rows are read one {@code Rows} batch at a time, so an answer with millions of rows never has
 * to fit in memory. The answer must be read to the end (or {@link #drain}ed) before the same
 * connection can send another query.
 */
public final class Answer {
    private final Client client;
    private final long id;
    private List<Column> columns;
    private final ArrayDeque<Object[]> batch = new ArrayDeque<>();
    private Done done;
    private boolean finished;

    private Answer(Client client, long id) {
        this.client = client;
        this.id = id;
    }

    /** Reads the answer up to its columns (or its end, when it has no table). */
    static Answer start(Client client, long id) throws IOException, ServerException {
        Answer a = new Answer(client, id);
        while (a.columns == null && !a.finished) {
            a.step();
        }
        return a;
    }

    /** The columns, or {@code null} when the query returned no table. */
    public List<Column> columns() {
        return columns == null ? null : Collections.unmodifiableList(columns);
    }

    /**
     * The next row, or {@code null} after the last one. Values are {@code null}, {@link String},
     * {@link Long} or {@link java.time.LocalDate}.
     *
     * @throws ServerException if the query failed part way
     */
    public Object[] nextRow() throws IOException, ServerException {
        while (batch.isEmpty() && !finished) {
            step();
        }
        return batch.poll();
    }

    /** The {@code Done} message, once the answer has been read to its end without an error. */
    public Done done() {
        return done;
    }

    public boolean isFinished() {
        return finished;
    }

    /**
     * Reads and drops the rest of the answer, so the connection can be used again. An error that
     * arrives while draining is dropped too: nobody is reading these rows any more.
     */
    public void drain() throws IOException {
        while (!finished) {
            batch.clear();
            try {
                step();
            } catch (ServerException e) {
                // The answer ended with an error; it is finished either way.
            }
        }
        batch.clear();
    }

    private void step() throws IOException, ServerException {
        Frame f = client.read();
        switch (f.type()) {
            case Protocol.COLUMNS: {
                BodyReader r = new BodyReader(f.body());
                checkId(r.u32());
                if (columns != null) {
                    throw client.fail("a second Columns message in one answer");
                }
                int n = r.u16();
                List<Column> cols = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    cols.add(new Column(r.str(), r.u8()));
                }
                columns = cols;
                break;
            }
            case Protocol.ROWS: {
                BodyReader r = new BodyReader(f.body());
                checkId(r.u32());
                if (columns == null) {
                    throw client.fail("Rows before Columns");
                }
                long n = r.u32();
                for (long i = 0; i < n; i++) {
                    Object[] row = new Object[columns.size()];
                    for (int c = 0; c < row.length; c++) {
                        row[c] = r.value();
                    }
                    batch.add(row);
                }
                break;
            }
            case Protocol.DONE: {
                Done d = Done.read(f.body());
                checkId(d.id());
                done = d;
                finished = true;
                break;
            }
            case Protocol.ERROR: {
                ServerException e = client.serverError(f.body());
                if (e.queryId() != 0) {
                    checkId(e.queryId());
                }
                finished = true;
                throw e;
            }
            default:
                if (Client.isKnown(f.type())) {
                    throw client.fail("unexpected message '" + (char) f.type() + "' in an answer");
                }
                // An unknown message type from a newer minor version: skip it (section 9).
        }
    }

    private void checkId(long got) throws ProtocolException {
        if (got != id) {
            throw client.fail("an answer for query " + got + " arrived while reading query " + id);
        }
    }
}
