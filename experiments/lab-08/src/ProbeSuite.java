import java.nio.file.Path;
public final class ProbeSuite {
    public static void main(String[] args) throws Exception {
        LogicProbe.main(args);
        HistoryProbe.run(Path.of(args[0]));
        RuntimeProbe.run();
        System.out.println("PROBES_PASS\tlogical oracle and actual thread probes; modeled closures only");
    }
}
