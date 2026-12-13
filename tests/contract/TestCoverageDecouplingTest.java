package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 113 — TQ-003 (SC-001, SC-003): on a GENERIC neutral-domain graph (interface + single impl + tests),
 * the read model produces method-level call-evidence coverage materially {@code > 3} (where naming-only links
 * historically dominate on OpenMRS), AND it is DECOUPLED from the resolver: adding more {@code calls} edges
 * (simulating feature 089 raising recall) increases coverage with NO read-model code change — because it reads
 * the persisted graph, not a resolver.
 *
 * <p>The single-implementor interface redirect (feature 064) is modeled as the persisted {@code calls} edge
 * already pointing at the IMPL method (declaring type {@code java.class}) — exactly what the indexer writes.
 */
class TestCoverageDecouplingTest {

    private static final List<Evidence> EV =
            List.of(new Evidence("test", "Fixture.java", 1, 1, "s", "f", Confidence.EXACT));
    private static final TestCoverageReadModel MODEL = new TestCoverageReadModel();

    private static Artifact art(String id, String kind, String name) {
        return new Artifact(id, kind, "root", name, name, name, name, "src/" + name + ".java",
                Map.of(), "test", "gen", EV);
    }

    private static Link link(String src, String tgt, String type, Confidence c) {
        return new Link(type + ":" + src + "->" + tgt, src, tgt, type, c, "r", Map.of(), "test", "gen", EV);
    }

    /** Generic neutral domain: 4 services, each an interface + single impl + a test calling the impl method. */
    private static List<Artifact> domainArtifacts() {
        List<Artifact> a = new ArrayList<>();
        for (String svc : List.of("Greeter", "Accountant", "Mailer", "Scheduler")) {
            String iface = "java.interface:com.acme." + svc + "Service";
            String impl = "java.class:com.acme." + svc + "ServiceImpl";
            String implMethod = "java.method:com.acme." + svc + "ServiceImpl#run()";
            String test = "test.junit.method:com.acme." + svc + "ServiceTest#shouldRun";
            a.add(art(iface, "java.interface", svc + "Service"));
            a.add(art(impl, "java.class", svc + "ServiceImpl"));
            a.add(art(implMethod, "java.method", "run"));
            a.add(art(test, "test.junit.method", "shouldRun"));
        }
        return a;
    }

    private static List<Link> baselineLinks() {
        // declares (impl -> impl method) + ONE calls edge per service (the 064-redirected impl method).
        List<Link> links = new ArrayList<>();
        for (String svc : List.of("Greeter", "Accountant", "Mailer", "Scheduler")) {
            String impl = "java.class:com.acme." + svc + "ServiceImpl";
            String implMethod = "java.method:com.acme." + svc + "ServiceImpl#run()";
            String test = "test.junit.method:com.acme." + svc + "ServiceTest#shouldRun";
            links.add(link(impl, implMethod, "declares", Confidence.EXACT));
            links.add(link(test, implMethod, "calls", Confidence.INFERRED));
        }
        return links;
    }

    private static int methodLevelCallEvidence(GraphSnapshot snap) {
        int count = 0;
        for (String svc : List.of("Greeter", "Accountant", "Mailer", "Scheduler")) {
            String test = "test.junit.method:com.acme." + svc + "ServiceTest#shouldRun";
            TestCoverageView view = MODEL.coverage(snap, test);
            count += (int) view.entries().stream()
                    .filter(e -> e.evidence().equals(TestCoverageView.EVIDENCE_CALL)
                            && e.targetKind().equals("java.method"))
                    .count();
        }
        return count;
    }

    @Test
    void methodLevelCoverageMateriallyExceedsThreeOnAGenericFixture() {
        GraphSnapshot snap = new GraphSnapshotStore().build("gen", "gen", domainArtifacts(), baselineLinks());

        int coverage = methodLevelCallEvidence(snap);

        // 4 tests each covering one impl method via call-evidence => 4 (materially > 3).
        assertThat(coverage).isGreaterThan(3).isEqualTo(4);
    }

    @Test
    void addingCallsEdgesIncreasesCoverageWithNoCodeChange() {
        int baseline = methodLevelCallEvidence(
                new GraphSnapshotStore().build("gen", "gen", domainArtifacts(), baselineLinks()));

        // Simulate feature 089 raising recall: add a second covered method per service + the calls edge.
        List<Artifact> artifacts = new ArrayList<>(domainArtifacts());
        List<Link> links = new ArrayList<>(baselineLinks());
        for (String svc : List.of("Greeter", "Accountant", "Mailer", "Scheduler")) {
            String impl = "java.class:com.acme." + svc + "ServiceImpl";
            String extraMethod = "java.method:com.acme." + svc + "ServiceImpl#stop()";
            String test = "test.junit.method:com.acme." + svc + "ServiceTest#shouldRun";
            artifacts.add(art(extraMethod, "java.method", "stop"));
            links.add(link(impl, extraMethod, "declares", Confidence.EXACT));
            links.add(link(test, extraMethod, "calls", Confidence.EXACT));
        }
        GraphSnapshot improved = new GraphSnapshotStore().build("gen", "gen", artifacts, links);

        int improvedCoverage = methodLevelCallEvidence(improved);

        // The SAME read model now reports more coverage purely because the graph carries more calls edges.
        assertThat(improvedCoverage).isGreaterThan(baseline).isEqualTo(8);
    }

    @Test
    void namingOnlyLinkNeverOverridesCallEvidenceOnTheGenericFixture() {
        List<Artifact> artifacts = new ArrayList<>(domainArtifacts());
        List<Link> links = new ArrayList<>(baselineLinks());
        // Add a naming-only FooTest -> FooImpl class link for one service that ALSO has call evidence.
        links.add(link("test.junit.method:com.acme.GreeterServiceTest#shouldRun",
                "java.class:com.acme.GreeterServiceImpl", "tests", Confidence.HEURISTIC));
        GraphSnapshot snap = new GraphSnapshotStore().build("gen", "gen", artifacts, links);

        TestCoverageView view =
                MODEL.coverage(snap, "test.junit.method:com.acme.GreeterServiceTest#shouldRun");

        // The naming-only class link is DROPPED (the class is already covered via the method's call evidence).
        assertThat(view.entries()).singleElement()
                .satisfies(e -> assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL));
        assertThat(view.notes().droppedRedundantNaming()).isEqualTo(1);
        assertThat(view.notes().namingOnlyCount()).isZero();
    }
}
