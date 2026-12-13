package smoke;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedReadModel;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 191 SC-004 — performance smoke at OpenMRS scale (~38K artifacts): the WORST-case path
 * (unfiltered {@code mode=no_test}: full per-subject coverage evaluation + the per-page
 * {@code totalMatched} recount) completes a full 200-entry page in under 1 second with the snapshot
 * already loaded, plus a cheap-mode page for contrast.
 */
class FindUnreferencedPerformanceSmokeTest {

    private static final int ARTIFACTS = 38_000;
    private static final List<Evidence> EVIDENCE =
            List.of(new Evidence("test", "Fixture.java", 1, 1, "snippet", "fixture", Confidence.EXACT));

    private static GraphSnapshot largeFixture() {
        List<Artifact> artifacts = new ArrayList<>(ARTIFACTS);
        List<Link> links = new ArrayList<>(ARTIFACTS);
        for (int i = 0; i < ARTIFACTS; i++) {
            String id = String.format("java.method:com.example.scale.C%05d#m()", i);
            artifacts.add(new Artifact(id, "java.method", "org.example.m" + (i % 40), "m" + i,
                    "com.example.scale.C" + i + "#m", "m" + i, "m" + i,
                    "src/com/example/scale/C" + i + ".java", Map.of(), "test", "gen-1", EVIDENCE));
        }
        // A realistic call mesh (~1 inbound link for 75% of methods) + some test coverage.
        for (int i = 0; i < ARTIFACTS - 1; i++) {
            if (i % 4 != 0) {
                String src = String.format("java.method:com.example.scale.C%05d#m()", i);
                String dst = String.format("java.method:com.example.scale.C%05d#m()", i + 1);
                links.add(new Link("calls:" + i, src, dst, "calls", Confidence.INFERRED,
                        "fixture", Map.of(), "test", "gen-1", EVIDENCE));
            }
        }
        for (int i = 0; i < 2_000; i++) {
            String testId = String.format("test.junit.method:com.example.scale.T%05d#t()", i);
            artifacts.add(new Artifact(testId, "test.junit.method", "root", "t" + i, "T" + i + "#t",
                    "t" + i, "t" + i, "src/test/T" + i + ".java", Map.of(), "test", "gen-1", EVIDENCE));
            String covered = String.format("java.method:com.example.scale.C%05d#m()", i * 19 % ARTIFACTS);
            links.add(new Link("tcalls:" + i, testId, covered, "calls", Confidence.INFERRED,
                    "fixture", Map.of(), "test", "gen-1", EVIDENCE));
        }
        return new GraphSnapshotStore().build("gen-1", "gen-1", artifacts, links);
    }

    private static EdgeTypeRegistry registry() {
        return EdgeTypeRegistry.build(List.of(
                new PluginDescriptor("java-source", "1.0.0", List.of(), List.of(), List.of(),
                        List.of("calls"), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of()),
                new PluginDescriptor("tests-junit", "1.0.0", List.of(), List.of(), List.of(),
                        List.of("tests", "same_method_as"), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of())), null);
    }

    @Test
    void unfilteredNoTestFullPageCompletesWithinOneSecondAtOpenMrsScale() {
        GraphSnapshot snapshot = largeFixture(); // build cost excluded: SC-004 is per-call latency.
        FindUnreferencedReadModel model = new FindUnreferencedReadModel();
        EdgeTypeRegistry registry = registry();
        List<String> active = List.of("java-source", "tests-junit");
        // Warm-up call outside the measured window (JIT parity with a warm server).
        model.find(snapshot,
                new FindUnreferencedRequest("no_test", null, null, null, null, "200", null, false),
                registry, active, "FRESH", EntrypointKindRegistry.empty());

        long started = System.nanoTime();
        FindUnreferencedResult result = model.find(snapshot,
                new FindUnreferencedRequest("no_test", null, null, null, null, "200", null, false),
                registry, active, "FRESH", EntrypointKindRegistry.empty());
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        assertThat(result.entries()).hasSize(200);
        assertThat(result.totalMatched()).isGreaterThan(30_000); // most of the corpus is untested.
        assertThat(elapsedMs)
                .as("unfiltered no_test full page took %d ms (SC-004 worst case)", elapsedMs)
                .isLessThan(1_000);
    }

    @Test
    void cheapModeFullPageIsAlsoSubSecond() {
        GraphSnapshot snapshot = largeFixture();
        FindUnreferencedReadModel model = new FindUnreferencedReadModel();

        long started = System.nanoTime();
        FindUnreferencedResult result = model.find(snapshot,
                new FindUnreferencedRequest("no_incoming", null, null, null, null, "200", null, null),
                registry(), List.of("java-source", "tests-junit"), "FRESH", EntrypointKindRegistry.empty());
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        assertThat(result.entries()).hasSize(200);
        assertThat(elapsedMs)
                .as("no_incoming full page took %d ms", elapsedMs)
                .isLessThan(1_000);
    }
}
