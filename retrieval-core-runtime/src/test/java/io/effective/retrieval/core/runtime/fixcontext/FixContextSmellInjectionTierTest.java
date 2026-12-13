package io.effective.retrieval.core.runtime.fixcontext;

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
 * Feature 334 FR-008 / TQ-010 — the tier-aware {@code coverage.untested-impact} population propagates to
 * {@code assemble_fix_context}'s injected smell section with NO surface-specific handling.
 *
 * <p><strong>A correction to TQ-010 as written.</strong> The task asked for the injected finding's SPLIT
 * METRICS to be asserted here. They cannot be: {@code FixContextPacket.SmellFindingView} is a deliberate
 * thin projection carrying {@code smellId} / {@code smellKind} / {@code confidence} / {@code evidence}
 * only — feature 268 chose to leave "metrics/explanation/followUp on {@code detect_smells}". Widening that
 * projection would be scope this feature did not spec, and asserting a field the section never carries would
 * be asserting a wish. What DOES propagate, and what FR-008 actually requires, is the finding
 * <em>population</em>: a subject silenced before 334 now carries an untested-impact finding in its packet.
 * That is asserted exactly here, and the metric split is asserted where it lives, on {@code detect_smells}
 * ({@code UntestedImpactTierTest}) and on the wire ({@code CoverageTierWireContractTest}).
 */
class FixContextSmellInjectionTierTest {

    private static final String GEN = "gen-334-fc";
    private static final int MIN = 25; // GraphSmellService.UNTESTED_IMPACT_MIN_COUNT

    private final FixContextReadModel readModel = new FixContextReadModel();

    /**
     * The propagation: a high-impact method whose ONLY coverage is a name match. Pre-334 the detector
     * produced nothing for it, so the packet's smell section carried no untested-impact entry; now it does.
     */
    @Test
    void aNameMatchedHighImpactSubjectNowCarriesAnUntestedImpactFindingInItsPacket() {
        GraphSnapshot g = highImpactMethod(MIN, 1);

        FixContextPacket packet = readModel.assemble(g, "java.method:target");

        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(packet.smellFindings()).isNotNull();
        List<FixContextPacket.SmellFindingView> untested = packet.smellFindings().findings().stream()
                .filter(v -> "coverage.untested-impact".equals(v.smellKind())).toList();
        assertThat(untested).hasSize(1);
        assertThat(untested.get(0).smellId()).isEqualTo("coverage.untested-impact:java.method:target");
        assertThat(untested.get(0).confidence()).isEqualTo("EXACT");
        assertThat(untested.get(0).evidence()).hasSize(1);
        assertThat(untested.get(0).evidence().get(0).path()).isEqualTo("target.java");
    }

    /** The negative half: a subject a test actually calls carries no untested-impact finding (FR-006). */
    @Test
    void aCallEvidenceCoveredSubjectCarriesNoUntestedImpactFinding() {
        GraphSnapshot g = highImpactMethodWithCallEvidence(MIN);

        FixContextPacket packet = readModel.assemble(g, "java.method:target");

        List<FixContextPacket.SmellFindingView> findings = packet.smellFindings() == null
                ? List.of() : packet.smellFindings().findings();
        assertThat(findings).noneMatch(v -> "coverage.untested-impact".equals(v.smellKind()));
    }

    // ===== fixtures =====

    private static GraphSnapshot highImpactMethod(int impact, int nameMatches) {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(method("java.method:target", "target"));
        addCallers(arts, links, impact - nameMatches);
        for (int i = 0; i < nameMatches; i++) {
            String id = "test.junit.method:TargetTest" + i + "#t";
            arts.add(test(id));
            links.add(link("tests", id, "java.method:target"));
        }
        return new GraphSnapshotStore().build(GEN, GEN, arts, links);
    }

    private static GraphSnapshot highImpactMethodWithCallEvidence(int impact) {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(method("java.method:target", "target"));
        addCallers(arts, links, impact - 1);
        arts.add(test("test.junit.method:TargetTest#t"));
        links.add(link("calls", "test.junit.method:TargetTest#t", "java.method:target"));
        return new GraphSnapshotStore().build(GEN, GEN, arts, links);
    }

    private static void addCallers(List<Artifact> arts, List<Link> links, int count) {
        for (int i = 0; i < count; i++) {
            String caller = "java.method:caller" + i;
            arts.add(method(caller, "caller" + i));
            links.add(link("calls", caller, "java.method:target"));
        }
    }

    private static Artifact method(String id, String name) {
        Evidence ev = new Evidence("test", name + ".java", 12, 14, "method", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", name, "com.example." + name, name, name,
                name + ".java:12", Map.of(), "test", GEN, List.of(ev));
    }

    private static Artifact test(String id) {
        Evidence ev = new Evidence("test", "T.java", 8, 9, "test", "fixture", Confidence.EXACT);
        return new Artifact(id, "test.junit.method", "root", id, id, id, id, "T.java:8",
                Map.of(), "test", GEN, List.of(ev));
    }

    private static Link link(String type, String from, String to) {
        Evidence ev = new Evidence("test", "T.java", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(type + ":" + from + "->" + to, from, to, type, Confidence.EXACT, "fixture",
                Map.of(), "test", GEN, List.of(ev));
    }
}
