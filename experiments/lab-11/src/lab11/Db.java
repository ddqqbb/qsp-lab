package lab11;

import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** Tiny JDBC convenience, not a transaction coordinator. Callers own one connection. */
public final class Db {
    private Db() {}
    public static Connection open() throws Exception {
        String pass = Files.readString(Path.of(System.getenv("PGPASSFILE"))).strip().split(":", 5)[4];
        Connection c = DriverManager.getConnection("jdbc:postgresql://127.0.0.1:" +
                System.getenv("PGPORT") + "/" + System.getenv("PGDATABASE"), System.getenv("PGUSER"), pass);
        c.setAutoCommit(false);
        execute(c, "SET statement_timeout = '5s'");
        execute(c, "SET lock_timeout = '500ms'");
        c.commit();
        return c;
    }
    public static int execute(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(sql)) {
            bind(s, args); return s.executeUpdate();
        }
    }
    public static List<Map<String,String>> rows(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(sql)) {
            bind(s, args);
            try (ResultSet r = s.executeQuery()) {
                var rows = new ArrayList<Map<String,String>>();
                while (r.next()) {
                    var row = new LinkedHashMap<String,String>();
                    for (int i = 1; i <= r.getMetaData().getColumnCount(); i++)
                        row.put(r.getMetaData().getColumnLabel(i), r.getString(i));
                    rows.add(Collections.unmodifiableMap(row));
                }
                return List.copyOf(rows);
            }
        }
    }
    public static Map<String,String> one(Connection c, String sql, Object... args) throws SQLException {
        var rows = rows(c, sql, args);
        if (rows.size() != 1) throw new IllegalStateException("Expected exactly one business row");
        return rows.getFirst();
    }
    public static void lock(Connection c, long key) throws SQLException {
        rows(c, "SELECT pg_advisory_xact_lock(?)", key);
    }
    private static void bind(PreparedStatement s, Object[] args) throws SQLException {
        for (int i = 0; i < args.length; i++) s.setObject(i + 1, args[i]);
    }
    /** Lossless JSON writer for the experiment's ordinary maps/lists/scalars. No parsing. */
    public static String json(Object x) {
        if (x == null) return "null";
        if (x instanceof Boolean || x instanceof Number) return x.toString();
        if (x instanceof Map<?,?> m) return "{" + String.join(",", m.entrySet().stream()
                .map(e -> json(e.getKey().toString()) + ":" + json(e.getValue())).toList()) + "}";
        if (x instanceof Iterable<?> xs) {
            var a = new ArrayList<String>(); for (Object v : xs) a.add(json(v));
            return "[" + String.join(",", a) + "]";
        }
        var out = new StringBuilder("\"");
        for (char ch : x.toString().toCharArray()) {
            if (ch == '"' || ch == '\\') out.append('\\').append(ch);
            else if (ch < 32) out.append(String.format("\\u%04x", (int)ch));
            else out.append(ch);
        }
        return out.append('"').toString();
    }
    public static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }
}
