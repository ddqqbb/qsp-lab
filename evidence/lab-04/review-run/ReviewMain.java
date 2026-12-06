import java.nio.file.Path;
public final class ReviewMain {
    public static void main(String[] args) throws Exception {
        SolverProbe.fixtures(Path.of(args[0]));
        SolverProbe.negativeControls();
        SolverProbe.limits();
        System.out.println("REVIEW\tPASS\tindependent-focused-rerun;no-benchmarks");
    }
}
