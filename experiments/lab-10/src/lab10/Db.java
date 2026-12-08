package lab10;

import java.nio.file.*;
import java.sql.*;
import java.util.Properties;

/** Private synthetic connection only. Never render these Properties or URLs to evidence. */
public final class Db {
    private final Properties p = new Properties();
    public Db(Path properties) throws Exception {
        try (var in = Files.newInputStream(properties)) { p.load(in); }
    }
    public Connection open() throws SQLException { return DriverManager.getConnection(p.getProperty("url"), p); }
    public Connection through(int port) throws SQLException {
        return DriverManager.getConnection("jdbc:postgresql://127.0.0.1:"+port+
            "/postgres?sslmode=disable&gssEncMode=disable&preferQueryMode=simple&socketTimeout=10", p);
    }
    public int port() { return Integer.parseInt(p.getProperty("port")); }
    public static int exec(Connection c, String sql, Object... args) throws SQLException {
        try (var s = c.prepareStatement(sql)) {
            for (int i=0;i<args.length;i++) s.setObject(i+1,args[i]);
            return s.executeUpdate();
        }
    }
    public static String value(Connection c, String sql, Object... args) throws SQLException {
        try (var s = c.prepareStatement(sql)) {
            for (int i=0;i<args.length;i++) s.setObject(i+1,args[i]);
            try (var r=s.executeQuery()) { if(!r.next()) return null; return r.getString(1); }
        }
    }
}
