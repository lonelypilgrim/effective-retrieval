import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Paths;

/**
 * Test harness for Feature 054 T028 (SC-003) rolling-upgrade test.
 *
 * Runs in a subprocess against the pre-054-baseline.jar so the legacy
 * GraphSnapshotStore.load is exercised on a snapshot file written by the
 * new Feature 054 code path. Prints "OK:&lt;artifactCount&gt;:&lt;linkCount&gt;"
 * to stdout on success, or "FAIL:&lt;message&gt;" on any exception.
 *
 * NOTE: this file is compiled at test time against the pre-054 jar's
 * classpath, so it sees the OLD GraphSnapshot record. The new GraphSnapshot
 * has the same shape (signature unchanged per Feature 054 plan), so the
 * legacy loader accepts the file.
 */
public class RollingUpgradeHarness {
    public static void main(String[] args) {
        if (args.length != 1) {
            System.out.println("FAIL:expected one argument (snapshot path)");
            System.exit(1);
        }
        try {
            GraphSnapshot snapshot = new GraphSnapshotStore().load(Paths.get(args[0]));
            System.out.println("OK:" + snapshot.artifacts().size() + ":" + snapshot.links().size());
        } catch (Exception ex) {
            System.out.println("FAIL:" + ex.getClass().getSimpleName() + ":" + ex.getMessage());
            System.exit(2);
        }
    }
}
