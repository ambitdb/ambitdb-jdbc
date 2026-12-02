# ambitdb-jdbc

The JDBC driver for [AmbitDB](https://github.com/ambitdb/ambitdb): ask AmbitDB questions from
DataGrip, DBeaver, IntelliJ, BI tools and Java programs.

```java
try (Connection c = DriverManager.getConnection("jdbc:ambitdb://localhost:7744/acme", "nir", token);
     PreparedStatement p = c.prepareStatement("reach from ? at ?")) {
    p.setString(1, "CI deploy key");
    p.setObject(2, LocalDate.of(2026, 11, 10));
    try (ResultSet rs = p.executeQuery()) {
        while (rs.next()) {
            System.out.println(rs.getString("name"));
        }
    }
}
```

Status: early prototype, version 0.1.0. One jar, no dependencies, runs on Java 17 or newer.

## How it works

The driver connects to a running AmbitDB server over TCP and speaks AmbitDB's wire protocol
(version 1.1, `docs/PROTOCOL.md` in the AmbitDB repo). Start a server first:

```
ambitdb serve company.ambit --listen            # one database on 127.0.0.1:7744
ambitdb serve data/ --listen --rules rules.toml # every NAME.ambit in data/, as database NAME
```

A server that others can reach should ask for a token and use TLS:

```
ambitdb tls self-signed --out certs/            # or use a certificate from your CA
ambitdb user add users.toml --name nir          # prints nir's token, once
ambitdb serve data/ --listen 0.0.0.0:7744 --users users.toml \
    --tls-cert certs/cert.pem --tls-key certs/key.pem
```

Queries are written in the **AmbitDB query language**, not SQL:

```
reach from "CI deploy key" at 2026-11-10 why
paths from key to db
diff since 2026-11-10 to "Customer database"
pairs count
stats
help
```

## Using it in DataGrip

1. Build the jar (`./gradlew jar`, giving `build/libs/ambitdb-jdbc-0.1.0.jar`) or download it.
2. In DataGrip: **Database** panel → **+** → **Driver**.
3. Name it `AmbitDB`. Under **Driver Files**, click **+** → **Custom JARs…** and pick the jar.
4. **Class**: `io.github.nirberko.ambitdb.jdbc.AmbitDriver`.
5. **URL templates**: add `jdbc:ambitdb://{host::localhost}[:{port::7744}][/{database}]`.
6. **Options** → **Dialect**: `Generic SQL`.
7. On the driver's **Options** tab, set **Keep-alive query** to `help` and **Transaction control**
   to **Auto**.
8. Click **OK**, then **+** → **Data Source** → **AmbitDB**. Fill in host and port. Leave
   **Database** empty to see every database on the server in one data source, or name one.
9. If the server has users: **Authentication** → **User & Password**, with your user name and your
   token as the password.
10. If the server uses TLS: on the **Advanced** tab set `tls` to `true`, and for a self-signed
    certificate set `tlsCaFile` to the path of its `cert.pem`.
11. **Test Connection**.
12. On the **Schemas** tab, tick **All databases** (or the ones you want), so the tree shows them.
13. Open a console and run `reach from "CI deploy key"`. The console's database switcher (top
    right) picks the database the console runs on.

What to expect:

- Results appear in the normal grid, with sorting, filtering and export.
- The server's one-line summary ("CI deploy key reaches 4 things") shows in the output pane as a
  warning.
- The tree shows each database with two folders: `things`, one entry per type of thing, and
  `connections`, one entry per kind of connection, each with its count. Opening an entry lists
  its rows. They are labels to browse, not tables: questions are queries in the console.
- The editor underlines AmbitDB queries as unknown SQL. They still run.

## Connection settings

`jdbc:ambitdb://HOST[:PORT][/DATABASE][?name=value&...]`. `jdbc:ambitdb:` alone means
`localhost:7744`.

One connection reaches every database the user may open. `DATABASE` is where it starts; without
it, the connection starts on the first database the user may open. `setCatalog` (DataGrip's
database switcher) moves later queries to another database: the driver opens a session to it
the first time and keeps it, since the protocol ties each session to one database. Result sets
already open keep reading from their own database. Settings can also be passed as connection
properties (DataGrip's **Advanced** tab), which win over the URL.

| Setting | Default | Meaning |
|---|---|---|
| `database` | (the first one) | The database to start on; the same as `/DATABASE` in the URL. |
| `user` | | Your user name. Optional: the token says who you are, and a different name is refused. |
| `password` | | Your token, from `ambitdb user add`. Empty for a server without users. |
| `tls` | `false` | `true` to use TLS. Required by servers started with `--tls-cert`. |
| `tlsCaFile` | | A PEM certificate to trust, such as `cert.pem` from `ambitdb tls self-signed`. Without it, the certificates Java trusts. |
| `tlsVerifyHostname` | `true` | Check that the certificate names the host you connect to. |
| `connectTimeout` | 10000 | Milliseconds to wait for the server to accept the connection. 0 waits forever. |
| `socketTimeout` | 0 | Milliseconds to wait for any answer. 0 waits forever. |

## What maps to what

| AmbitDB | JDBC |
|---|---|
| text column | `VARCHAR`, `getString` |
| int column | `BIGINT`, `getLong` / `getInt`; `getObject` gives a `Long` |
| date column | `DATE`, `getDate` / `getObject(i, LocalDate.class)`; `getString` gives `YYYY-MM-DD` |
| `?` in a prepared statement | a protocol parameter (`$1`, `$2`, ...): always a value, never a query word |
| the answer's summary line | an `SQLWarning` on the statement and the result set |
| error codes | SQLState: `syntax` 42000, `not_found` 42704, `invalid` 22023, connection errors 08xxx |
| `reload` | `execute` returns `false`, update count 0 |
| databases | catalogs: `getCatalogs()` lists those the user may open, `getCatalog()` / `setCatalog()` the one queries run on |
| a database's types of things and kinds of connections | schemas `things` and `connections`, with one table each, for browsing |
| the logged-in user | `getMetaData().getUserName()` |

AmbitDB is read-only over the network and has no transactions: auto-commit is always on and
`commit` / `rollback` do nothing. Result sets are forward-only and read-only. Rows arrive in
batches as `next()` asks for them, so large answers (`pairs`) never have to fit in memory.

## Building and testing

```
./gradlew test                                  # unit tests, plus integration tests below
AMBITDB_BIN=/path/to/ambitdb ./gradlew test     # integration tests start a real server
AMBITDB_LARGE_TESTS=1 ./gradlew test            # also the 3,000-person streaming test
```

`WireTest` replays the byte-by-byte examples from the protocol spec against a scripted server and
checks every byte the driver sends. `DriverTest` runs the driver against a real `ambitdb serve`;
`SecurityTest` does the same with two databases, two users and TLS.

The `Base*.java` classes are generated from the JDK's `java.sql` interfaces by
`scripts/generate_bases.py`; they answer every method AmbitDB does not support with a clear error.
Do not edit them by hand.

## License

Apache-2.0
