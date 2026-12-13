package io.effective.retrieval.core.runtime.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 334 TQ-007 — pins a CROSS-CLASS invariant that feature 334's detector gate silently depends on.
 *
 * <p>{@code GraphSmellService} decides "is this artifact untested?" from
 * {@code TestCoverageView.notes().callEvidenceCount()}. Those notes are counted over the CAPPED entry list
 * ({@code TestCoverageReadModel:350-357}, cap {@code MAX_COVERAGE_ENTRIES}), so a zero count would be a cap
 * artefact — and the whole feature a false negative — <em>unless</em> call-evidence entries are guaranteed
 * to survive the cap.
 *
 * <p>They are, because {@code ENTRY_ORDER} ranks evidence kind FIRST and the sort runs BEFORE the cap: call
 * evidence occupies a prefix, so if any exists at least one survives any cap ≥ 1, and
 * {@code callEvidenceCount == 0} over the capped list is a sound zero over the full list.
 *
 * <p>This test exists so that reordering {@code ENTRY_ORDER} breaks a test that NAMES that dependency,
 * rather than silently making {@code coverage.untested-impact} under-report. It pins behaviour that already
 * shipped; it is green before and after feature 334.
 */
class CoverageEntryOrderInvariantTest {

    private static final String GEN = "gen-334";

    @Test
    void everyCallEvidenceEntryPrecedesEveryNamingOnlyEntry() {
        // Naming-only test ids sort ALPHABETICALLY FIRST, so an artifactId-only ordering would put them
        // ahead. Only the evidence-kind key produces the asserted order.
        GraphSnapshot g = subjectCoveredBy(List.of("test.junit.method:Zeta#t", "test.junit.method:Yankee#t"),
                List.of("test.junit.method:Alpha#t", "test.junit.method:Bravo#t"));

        List<TestCoverageView.CoverageEntry> entries =
                new TestCoverageReadModel().coverage(g, "java.method:target").entries();

        assertThat(entries).extracting(TestCoverageView.CoverageEntry::targetId)
                .containsExactly("test.junit.method:Yankee#t", "test.junit.method:Zeta#t",
                        "test.junit.method:Alpha#t", "test.junit.method:Bravo#t");
        assertThat(entries).extracting(TestCoverageView.CoverageEntry::evidence)
                .containsExactly(TestCoverageView.EVIDENCE_CALL, TestCoverageView.EVIDENCE_CALL,
                        TestCoverageView.EVIDENCE_NAMING, TestCoverageView.EVIDENCE_NAMING);
    }

    /**
     * The consequence the detector relies on: with more naming-only entries than the cap can hold, the
     * single call-evidence entry still survives, so {@code callEvidenceCount} is never zeroed by truncation.
     */
    @Test
    void oneCallEvidenceEntrySurvivesEvenWhenNamingOnlyEntriesOverflowTheCap() {
        List<String> naming = new ArrayList<>();
        for (int i = 0; i < TestCoverageReadModel.MAX_COVERAGE_ENTRIES + 25; i++) {
            naming.add(String.format("test.junit.method:Name%03d#t", i));
        }
        GraphSnapshot g = subjectCoveredBy(List.of("test.junit.method:Zeta#t"), naming);

        TestCoverageView view = new TestCoverageReadModel().coverage(g, "java.method:target");

        assertThat(view.truncated()).isTrue();
        assertThat(view.entries()).hasSize(TestCoverageReadModel.MAX_COVERAGE_ENTRIES);
        assertThat(view.entries().get(0).targetId()).isEqualTo("test.junit.method:Zeta#t");
        assertThat(view.notes().callEvidenceCount()).isEqualTo(1);
        assertThat(view.notes().namingOnlyCount()).isEqualTo(TestCoverageReadModel.MAX_COVERAGE_ENTRIES - 1);
    }

    // ===== fixture =====

    /** A {@code java.method} covered by the given tests via {@code calls} (call evidence) and {@code tests} (naming). */
    private static GraphSnapshot subjectCoveredBy(List<String> callingTestIds, List<String> namingTestIds) {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(method("java.method:target", "target"));
        for (String id : callingTestIds) {
            arts.add(test(id));
            links.add(link("calls", id, "java.method:target"));
        }
        for (String id : namingTestIds) {
            arts.add(test(id));
            links.add(link("tests", id, "java.method:target"));
        }
        return new GraphSnapshotStore().build(GEN, GEN, arts, links);
    }

    private static Artifact method(String id, String name) {
        Evidence ev = new Evidence("test", name + ".java", 1, 2, "method", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", name, "com.example." + name, name, name,
                name + ".java:1", Map.of(), "test", GEN, List.of(ev));
    }

    private static Artifact test(String id) {
        Evidence ev = new Evidence("test", "T.java", 1, 2, "test", "fixture", Confidence.EXACT);
        return new Artifact(id, "test.junit.method", "root", id, id, id, id, "T.java:1",
                Map.of(), "test", GEN, List.of(ev));
    }

    private static Link link(String type, String from, String to) {
        Evidence ev = new Evidence("test", "T.java", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(type + ":" + from + "->" + to, from, to, type, Confidence.EXACT, "fixture",
                Map.of(), "test", GEN, List.of(ev));
    }
}
