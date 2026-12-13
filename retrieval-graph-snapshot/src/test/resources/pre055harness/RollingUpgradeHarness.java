import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Paths;

/**
 * Test harness for Feature 055 T031 (SC-003) rolling-upgrade test.
 *
 * Runs in a subprocess against the pre-055-baseline.jar so the
 * pre-055 GraphSnapshotStore.load is exercised on a snapshot file
 * written by the new Feature 055 code path. Prints
 * "OK:&lt;artifactCount&gt;:&lt;linkCount&gt;" to stdout on success, or
 * "FAIL:&lt;ExceptionClass&gt;:&lt;message&gt;" on any exception.
 *
 * NOTE: this file is compiled at test time against the pre-055 jar's
 * classpath, so it sees the OLD GraphSnapshot record (not the 055
 * interface). The pre-055 GraphSnapshot record exposes:
 *   - artifacts() returning List&lt;Artifact&gt;
 *   - links() returning List&lt;Link&gt;
 * Both are used below. The new Feature 055 GraphSnapshot file emits
 * the same graph-snapshot.v1 wire format, so the old loader accepts it.
 */
public class RollingUpgradeHarness {
    public static void main(String[] args) {
        if (args.length != 1) {
            System.out.println("FAIL:expected one argument (snapshot path)");
            System.exit(1);
        }
        try {
            GraphSnapshot snapshot = new GraphSnapshotStore().load(Paths.get(args[0]));
            // Pre-055 GraphSnapshot record exposes artifacts() as List and links() as List.
            int artifactCount = snapshot.artifacts().size();
            int linkCount = snapshot.links().size();
            System.out.println("OK:" + artifactCount + ":" + linkCount);
        } catch (Exception ex) {
            System.out.println("FAIL:" + ex.getClass().getSimpleName() + ":" + ex.getMessage());
            System.exit(2);
        }
    }
}
