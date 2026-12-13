package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.mcp.tools.ExplainStackTraceTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 193 (FR-030 — the 173/188 byte lesson at the WIRE level) — the SERVED bytes are
 * byte-identical across two snapshots holding the SAME logical artifacts persisted in
 * ADVERSARIALLY different insertion orders (record equality would mask candidate-order or
 * map-order leakage; this compares the exact {@code ResponseJson} bytes the MCP seam serializes).
 */
class ExplainStackTraceWireDeterminismTest {

    @TempDir
    Path rootA;

    @TempDir
    Path rootB;

    private static Artifact method(String typeFqn, String name, String params, int start, int end) {
        String qualified = typeFqn + "#" + name + "(" + params + ")";
        Evidence evidence = new Evidence("test", "src/Svc.java", start, end, "d", "f", Confidence.EXACT);
        return new Artifact("java.method:" + qualified, "java.method", "root", name, qualified,
                "m " + qualified, qualified, "src/Svc.java",
                Map.of("containingType", typeFqn, "packageName", "com.x"), "test", "g1",
                List.of(evidence));
    }

    private static Artifact type(String fqn) {
        Evidence evidence = new Evidence("test", "src/Svc.java", 1, 99, "d", "f", Confidence.EXACT);
        return new Artifact("java.class:" + fqn, "java.class", "root",
                fqn.substring(fqn.lastIndexOf('.') + 1), fqn, "t " + fqn, fqn, "src/Svc.java",
                Map.of("packageName", "com.x"), "test", "g1", List.of(evidence));
    }

    private static void persist(Path root, long shuffleSeed) throws Exception {
        List<Artifact> artifacts = new ArrayList<>(List.of(
                type("com.x.Svc"),
                method("com.x.Svc", "run", "", 10, 20),
                method("com.x.Svc", "run", "int", 22, 30),
                method("com.x.Svc", "run", "int,int", 32, 40),
                method("com.x.Svc", "stop", "", 42, 50)));
        Collections.shuffle(artifacts, new Random(shuffleSeed));
        Path path = IndexingCoordinator.graphSnapshotPath(root);
        Files.createDirectories(path.getParent());
        new GraphSnapshotStore().save(path,
                new GraphSnapshotStore().build("g1", "gg1", artifacts, List.of()));
    }

    @Test
    void adversarialInsertionOrdersServeByteIdenticalResponses() throws Exception {
        persist(rootA, 7L);
        persist(rootB, 4242L);
        // An ambiguous frame (3 overload candidates) + an exact frame: candidate ordering and the
        // whole wire projection must come from the pinned sorts, not insertion order.
        String trace = "java.lang.RuntimeException: x\n"
                + "\tat com.x.Svc.run(Unknown Source)\n"
                + "Caused by: java.io.IOException: y\n"
                + "\tat com.x.Svc.stop(Svc.java:45)\n";

        String servedA = serve(rootA, trace);
        String servedB = serve(rootB, trace);

        assertThat(servedB).isEqualTo(servedA);
        var tree = ResponseJson.mapper().readTree(servedA);
        assertThat(tree.path("frames").get(0).path("candidates"))
                .extracting(c -> c.path("artifactId").asText())
                .containsExactly("java.method:com.x.Svc#run()", "java.method:com.x.Svc#run(int)",
                        "java.method:com.x.Svc#run(int,int)");
        assertThat(tree.path("recommendation").path("artifactId").asText())
                .isEqualTo("java.method:com.x.Svc#stop()");
    }

    private static String serve(Path root, String trace) {
        // The canonical byte seam: the SHARED service + the ONE toPayload mapping + ResponseJson
        // (the same projection both surfaces serialize; the MADD wrapper is byte-transparent for
        // direct delivery — proven separately by ExplainStackTraceMaddSeamTest).
        io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainResult result =
                new io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainService()
                        .explain(root, trace, new GraphSnapshotStore(), "FRESH");
        return ResponseJson.toJson(ExplainStackTraceTool.toPayload(result));
    }
}
