package io.effective.retrieval.tests.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.ReviewContextCommand;
import io.effective.retrieval.cli.commands.SmellsCommand;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.review.Candidate;
import io.effective.retrieval.core.api.model.review.CoverageSection;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.review.AssembleReviewContextService;
import io.effective.retrieval.core.runtime.review.ReviewContextAssembler;
import io.effective.retrieval.core.runtime.review.ReviewPacketWire;
import io.effective.retrieval.core.runtime.review.ReviewTargetSearch;
import io.effective.retrieval.core.runtime.review.TargetResolver;
import io.effective.retrieval.core.runtime.smells.DetectSmellsRequest;
import io.effective.retrieval.core.runtime.smells.GraphSmellService;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.mcp.tools.DetectSmellsTool;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 334 TQ-009 (RC-003) — the evidence-tier fields are present with exact values on the DELIVERED
 * MCP and CLI surfaces, not merely on the in-process records.
 *
 * <p>An in-process assertion cannot catch a wire-layer omission: the runtime could hold the right split and
 * the payload builder could still fail to emit it, leaving the agent exactly as blind as before. Both
 * surfaces are asserted for both consumers, over the same fixture.
 */
class CoverageTierWireContractTest {

    private static final String GEN = "gen-334-wire";
    private static final int MIN = GraphSmellService.UNTESTED_IMPACT_MIN_COUNT;
    private static final String SUBJECT = "java.method:target";
    private static final String NAMING_TEST = "test.junit.method:AlphaNameTest#t";
    private static final String CALL_TEST = "test.junit.method:ZuluCallTest#t";

    // ===== detect_smells: the metric split on both surfaces =====

    @Test
    void mcpDetectSmellsPayloadCarriesTheMetricSplitWithExactValues() {
        DetectSmellsResult result = new GraphSmellService().detectSmells(namingOnlyHighImpact(), "CURRENT",
                new DetectSmellsRequest(null, Set.of(GraphSmellService.KIND_UNTESTED_IMPACT), 50, null, null));

        Map<String, Object> payload = DetectSmellsTool.toPayload(result);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> findings = (List<Map<String, Object>>) payload.get("findings");
        Map<String, Object> mine = findings.stream()
                .filter(f -> "coverage.untested-impact".equals(f.get("smellKind")))
                .filter(f -> ((List<?>) f.get("subjects")).contains(SUBJECT))
                .findFirst().orElseThrow();
        @SuppressWarnings("unchecked")
        Map<String, Object> metrics = (Map<String, Object>) mine.get("metrics");

        assertThat(metrics).containsEntry("impactCount", MIN)
                .containsEntry("callEvidenceTests", 0)
                .containsEntry("namingOnlyTests", 1)
                .containsEntry("coveringTests", 1)
                .containsEntry("coveringTestsTruncated", false)
                .containsEntry("threshold", MIN);
        // Key ORDER is part of the deterministic contract, and the split must precede the total it explains.
        assertThat(metrics.keySet()).containsExactly("impactCount", "callEvidenceTests", "namingOnlyTests",
                "coveringTests", "coveringTestsTruncated", "threshold");
    }

    @Test
    void cliSmellsRenderingCarriesTheMetricSplit() {
        DetectSmellsResult result = new GraphSmellService().detectSmells(namingOnlyHighImpact(), "CURRENT",
                new DetectSmellsRequest(null, Set.of(GraphSmellService.KIND_UNTESTED_IMPACT), 50, null, null));

        String rendered = new SmellsCommand(null, null, 50, null, null).render(result);

        assertThat(rendered).contains("callEvidenceTests=0")
                .contains("namingOnlyTests=1")
                .contains("coveringTests=1");
        // The pre-334 sentence claimed something false about a name-matched artifact.
        assertThat(rendered).doesNotContain("zero covering tests");
    }

    // ===== assemble_review_context: the label and the counts on both surfaces =====

    @Test
    void mcpReviewPacketCarriesEvidenceKindAndSectionCountsWithExactValues() {
        Map<String, Object> wire = ReviewPacketWire.toWire(reviewPacket());

        Map<String, Object> coverage = coverageOf(wire);
        assertThat(coverage).containsEntry("callEvidenceCount", 1).containsEntry("namingOnlyCount", 1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tests = (List<Map<String, Object>>) coverage.get("coveringTests");
        assertThat(tests).extracting(m -> m.get("artifactId")).containsExactly(CALL_TEST, NAMING_TEST);
        assertThat(tests).extracting(m -> m.get("evidenceKind"))
                .containsExactly("call-evidence", "naming-only");
        // The pre-existing source-reference list keeps its own key — the reason the new one is evidenceKind.
        assertThat(tests.get(0)).containsKey("evidence");
    }

    /**
     * The CLI half of the review consumer. Without this the class asserted MCP+CLI for the detector but only
     * MCP for the packet, so a CLI renderer that dropped the label would have passed here.
     */
    @Test
    void cliReviewRenderingCarriesEvidenceKindAndSectionCounts() {
        String rendered = new ReviewContextCommand().render(reviewPacket());

        assertThat(rendered).contains("callEvidenceCount=1").contains("namingOnlyCount=1");
        assertThat(rendered).contains(CALL_TEST + " [call-evidence, ")
                .contains(NAMING_TEST + " [naming-only, ");
        assertThat(rendered.indexOf(CALL_TEST)).isLessThan(rendered.indexOf(NAMING_TEST));
    }

    @Test
    void theInProcessSectionAgreesWithTheWirePayload() {
        CoverageSection section = reviewPacket().deterministic().targets().get(0).coverage();
        Map<String, Object> coverage = coverageOf(ReviewPacketWire.toWire(reviewPacket()));

        assertThat(coverage.get("callEvidenceCount")).isEqualTo(section.callEvidenceCount());
        assertThat(coverage.get("namingOnlyCount")).isEqualTo(section.namingOnlyCount());
        assertThat(section.callEvidenceCount()).isEqualTo(1);
        assertThat(section.namingOnlyCount()).isEqualTo(1);
    }

    // ===== helpers =====

    /**
     * Targets here are given as artifact ids, so the resolver never consults the search port; an empty
     * implementation is the honest stub rather than a fixture that pretends to search.
     */
    private static final ReviewTargetSearch NO_SEARCH = new ReviewTargetSearch() {
        @Override
        public List<Candidate> byName(String name, int cap) {
            return List.of();
        }

        @Override
        public List<Candidate> byPath(String path, int cap) {
            return List.of();
        }
    };

    @SuppressWarnings("unchecked")
    private static Map<String, Object> coverageOf(Map<String, Object> wire) {
        Map<String, Object> deterministic = (Map<String, Object>) wire.get("deterministic");
        List<Map<String, Object>> targets = (List<Map<String, Object>>) deterministic.get("targets");
        return (Map<String, Object>) targets.get(0).get("coverage");
    }

    private static ReviewPacket reviewPacket() {
        ReviewContextAssembler assembler = new ReviewContextAssembler(
                new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                new TestCoverageReadModel(), new GraphTraversalService());
        ReviewControls controls = new ReviewControls(List.of(), 1, Confidence.HEURISTIC,
                ReviewControls.DEFAULT_MAX_CONTEXT_ITEMS, ReviewControls.DEFAULT_MAX_RESPONSE_SIZE,
                ReviewControls.DEFAULT_PER_SECTION_CAP);
        return new AssembleReviewContextService(new TargetResolver(NO_SEARCH), assembler)
                .assembleFromSnapshot(mixedEvidence(), "code-reviewer",
                        List.of(new ReviewTarget(SUBJECT, TargetKind.ARTIFACT_ID)), List.of(), controls,
                        ReviewExecution.defaults(), null);
    }

    /** A high-impact method whose only coverage is one name match. */
    private static GraphSnapshot namingOnlyHighImpact() {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(method(SUBJECT, "target"));
        for (int i = 0; i < MIN - 1; i++) {
            arts.add(method("java.method:caller" + i, "caller" + i));
            links.add(link("calls", "java.method:caller" + i, SUBJECT));
        }
        arts.add(test(NAMING_TEST));
        links.add(link("tests", NAMING_TEST, SUBJECT));
        return new GraphSnapshotStore().build(GEN, GEN, arts, links);
    }

    /** A subject covered by one call-evidence test and one name match. */
    private static GraphSnapshot mixedEvidence() {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(method(SUBJECT, "target"));
        arts.add(test(CALL_TEST));
        arts.add(test(NAMING_TEST));
        links.add(link("calls", CALL_TEST, SUBJECT));
        links.add(link("tests", NAMING_TEST, SUBJECT));
        return new GraphSnapshotStore().build(GEN, GEN, arts, links);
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
