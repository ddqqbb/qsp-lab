import java.net.http.HttpResponse;
public final class CleanupReviewProbe {
  public static void main(String[] args) throws Exception {
    long started = System.nanoTime();
    try {
      try (var platform = new AsyncBoundaryProbe.Platform();
           var executor = new AsyncBoundaryProbe.PausedExecutor();
           var client = AsyncBoundaryProbe.client(executor)) {
        client.sendAsync(AsyncBoundaryProbe.request(platform, new AsyncBoundaryProbe.ProbeBody()), HttpResponse.BodyHandlers.discarding());
        throw new AssertionError("review injected failure before executor release");
      }
    } catch (AssertionError expected) {
      if (!expected.getMessage().startsWith("review injected")) throw expected;
      System.out.println("REVIEW_CLEANUP\tEXPECTED_FAILURE_CLEANED\tms=" + (System.nanoTime()-started)/1_000_000);
    }
  }
}
