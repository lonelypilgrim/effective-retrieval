package io.effective.retrieval.cluster.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import static io.effective.retrieval.cluster.core.ClusterStateFixtures.*;

/** Child-only process boundaries; no mutable system property or parent-JVM hook. */
public final class ClusterStateCrashWorker {
    public static void main(String[] args) {
        Path workspace = Path.of(args[0]);
        String operation = args[1];
        ClusterStateStore.Phase boundary = ClusterStateStore.Phase.valueOf(args[2]);
        String filename = args.length > 3 ? args[3] : "";
        AtomicBoolean intentVisible = new AtomicBoolean();
        var store = new ClusterStateStore((phase, path) -> {
            if (operation.equals("intent-force")) {
                if (phase == ClusterStateStore.Phase.AFTER_INTENT_CONTROL) { intentVisible.set(true); }
                if (phase == ClusterStateStore.Phase.FORCE_DIRECTORY && intentVisible.get()) {
                    throw new IOException("child failed directory force after visible intent");
                }
            } else if (phase == boundary && (filename.isEmpty() || path.getFileName().toString().equals(filename))) {
                Runtime.getRuntime().halt(86);
            }
        });
        try {
            if (operation.equals("publish")) {
                store.publish(workspace, snapshot("C"), lineage("C"), "signature-C");
            } else if (operation.equals("reset")) {
                store.resetPending(workspace, snapshot("C"), lineage("C"), "signature-C");
            } else {
                store.invalidate(workspace);
            }
        } catch (ClusterSnapshotLoadException failure) {
            if (operation.equals("intent-force") && failure.intentVisible() && !failure.intentDurable()) {
                Runtime.getRuntime().halt(87);
            }
            throw failure;
        }
        throw new AssertionError("Requested child boundary was not reached");
    }
}
