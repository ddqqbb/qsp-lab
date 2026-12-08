package lab11;

import java.sql.Connection;
import java.util.*;
import static lab11.Db.*;

/** Only the local Account evidence needed at this seam. No acquisition endpoint. */
public final class Account {
    public record Basis(Map<String,String> head, List<Map<String,String>> observations) {}
    public static Basis read(Connection c, String account) throws Exception {
        return new Basis(one(c,"SELECT * FROM a_head WHERE account=?",account),
                rows(c,"SELECT * FROM a_observation WHERE account=? ORDER BY id",account));
    }
    public static void lock(Connection c, String account) throws Exception {
        rows(c,"SELECT account FROM a_head WHERE account=? FOR UPDATE NOWAIT",account);
        rows(c,"SELECT id FROM a_observation WHERE account=? ORDER BY id FOR UPDATE NOWAIT",account);
    }
    public static void check(Basis b) {
        require("t".equals(b.head.get("local_complete")),"Local Account membership unproved");
        require("f".equals(b.head.get("blocked")),"Account objective restriction");
        // unresolved remote knowledge and historical observations remain explicit.
    }
}
