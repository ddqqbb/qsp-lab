package lab11;

import java.sql.Connection;
import java.util.*;
import static lab11.Db.*;

public final class Strategy {
    public static Map<String,String> read(Connection c, String scope) throws Exception {
        return one(c,"SELECT * FROM s_runtime WHERE scope=?",scope);
    }
    public static void lock(Connection c, String scope) throws Exception {
        rows(c,"SELECT scope FROM s_runtime WHERE scope=? FOR UPDATE NOWAIT",scope);
    }
    public static void check(Map<String,String> b) {
        require("ENDING".equals(b.get("phase")) && b.get("closure_evidence") != null,
                "Old local execution closure unproved");
    }
    public static void finish(Connection c,String scope,String operation,long cutoff) throws Exception {
        require(execute(c,"UPDATE s_runtime SET phase='ENDED',generation=generation+1,final_op=?,ended_us=? " +
                "WHERE scope=? AND phase='ENDING' AND closure_evidence IS NOT NULL",operation,cutoff,scope)==1,
                "Strategy final participation failed");
    }
    /** Representative old callback: preserves historical H instead of resetting it at end. */
    public static boolean oldCallback(Connection c,String scope,long originalGeneration) throws Exception {
        return execute(c,"UPDATE s_runtime SET historical_h=999 WHERE scope=? AND phase='RUNNING' " +
                "AND generation=?",scope,originalGeneration)==1;
    }
}
