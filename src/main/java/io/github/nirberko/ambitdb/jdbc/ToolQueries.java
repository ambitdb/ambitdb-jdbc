package io.github.nirberko.ambitdb.jdbc;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The few SQL queries tools send on their own, turned into AmbitDB queries.
 *
 * <p>AmbitDB does not speak SQL, and this is not an SQL layer: it recognises exactly two shapes
 * that tools such as DataGrip send without the user typing them.
 *
 * <ul>
 *   <li>{@code select 1}, the keep-alive check: answered with a ping to the server.
 *   <li>{@code SELECT t.* FROM acme.things.key t LIMIT 501}, sent when an entry of the database
 *       tree is opened: run as {@code list things key limit 501} on the database {@code acme}.
 * </ul>
 *
 * Anything else is sent as it is, and must be in the AmbitDB query language.
 */
final class ToolQueries {
    private ToolQueries() {}

    private static final Pattern SELECT_ONE =
            Pattern.compile("(?i)select\\s+1(?:\\s+as\\s+\\w+)?(?:\\s+from\\s+dual)?");

    private static final String NAME = "(?:\"(?:[^\"]|\"\")+\"|[\\w.-]+)";

    /** {@code SELECT [alias.]* FROM [catalog.]things|connections.NAME [[AS] alias] [LIMIT n]}. */
    private static final Pattern BROWSE = Pattern.compile(
            "(?is)select\\s+(?:[\\w\"]+\\.)?\\*\\s+from\\s+(?:(?<db>" + NAME + ")\\.)?"
                    + "(?<q>\"?)(?<schema>things|connections)\\k<q>\\.(?:\"(?<quoted>(?:[^\"]|\"\")+)\"|(?<plain>[\\w.-]+))"
                    + "(?:\\s+(?:as\\s+)?(?!limit\\b)[\\w\"]+)?"
                    + "(?:\\s+limit\\s+(?<limit>\\d+))?(?:\\s+offset\\s+0)?");

    /**
     * One type of thing or kind of connection to list, at most {@code limit} rows (null: all), in
     * the database {@code catalog} (null: the connection's current one).
     */
    record Browse(String catalog, boolean connections, String label, Long limit) {
        /** The AmbitDB query; the label travels as parameter $1. */
        String query() {
            return "list " + (connections ? "connections" : "things") + " $1" + (limit == null ? "" : " limit " + limit);
        }
    }

    /** Any SELECT that reads from the things or connections of the database tree. */
    private static final Pattern TREE_SELECT = Pattern.compile(
            "(?is)select\\s.*?\\sfrom\\s+(?:" + NAME + "\\.)?\"?(?:things|connections)\"?\\..*");

    /**
     * Why a SELECT on a tree entry that is not a plain browse cannot run, or {@code null} when
     * {@code line} is not one. Tools send these when a grid is sorted, filtered, counted or paged
     * on the server; a clear reason beats "unknown command 'select'".
     */
    static String unsupported(String line) {
        if (!TREE_SELECT.matcher(line).matches()) {
            return null;
        }
        String l = line.toLowerCase(Locale.ROOT);
        if (l.matches("(?s).*\\bcount\\s*\\(.*")) {
            return "AmbitDB cannot count rows with SQL; the count is in the note shown with the rows "
                    + "(for example \"20000 things of key, showing 500\")";
        }
        if (l.matches("(?s).*\\b(order\\s+by|where)\\b.*")) {
            return "AmbitDB cannot sort or filter with SQL. In DataGrip, turn off sorting and filtering "
                    + "on the server for this data source (data editor settings), so the grid does it itself";
        }
        if (l.matches("(?s).*\\boffset\\s+[1-9].*")) {
            return "AmbitDB can only show a tree entry from its first row; raise the row limit instead of paging";
        }
        return "AmbitDB does not speak SQL; to see rows, use the AmbitDB query "
                + "`list things TYPE` or `list connections KIND`";
    }

    private static final Pattern EDIT =
            Pattern.compile("(?is)(?:update|insert\\s+into|delete\\s+from|merge\\s+into|replace\\s+into|truncate)\\b.*");

    /**
     * Why an edit cannot run, or {@code null} when {@code line} is not one. Tools send these when
     * a cell in a grid is changed; AmbitDB is read-only over the network.
     */
    static String edit(String line) {
        if (!EDIT.matcher(line).matches()) {
            return null;
        }
        return "AmbitDB is read-only over the network, so this change was not saved. Revert it in the grid; "
                + "in DataGrip, tick Read-only in the data source's options to stop edits. Data changes "
                + "go through `ambitdb sync` or `ambitdb apply` where the database file is";
    }

    static boolean isSelectOne(String line) {
        return SELECT_ONE.matcher(line).matches();
    }

    /** The browse request in {@code line}, or {@code null} when it is not one. */
    static Browse browse(String line) {
        Matcher m = BROWSE.matcher(line);
        if (!m.matches()) {
            return null;
        }
        boolean connections = m.group("schema").equalsIgnoreCase("connections");
        String label = m.group("quoted") != null ? m.group("quoted").replace("\"\"", "\"") : m.group("plain");
        Long limit = m.group("limit") == null ? null : Long.valueOf(m.group("limit"));
        String db = m.group("db");
        if (db != null && db.startsWith("\"")) {
            db = db.substring(1, db.length() - 1).replace("\"\"", "\"");
        }
        return new Browse(db, connections, label, limit);
    }
}
