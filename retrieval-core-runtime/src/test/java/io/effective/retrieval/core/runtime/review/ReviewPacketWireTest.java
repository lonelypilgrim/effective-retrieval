package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.review.CoverageRef;
import io.effective.retrieval.core.api.model.review.CoverageSection;
import io.effective.retrieval.core.api.model.review.DeterministicZone;
import io.effective.retrieval.core.api.model.review.ImpactRef;
import io.effective.retrieval.core.api.model.review.ImpactSection;
import io.effective.retrieval.core.api.model.review.MemberRef;
import io.effective.retrieval.core.api.model.review.Neighbor;
import io.effective.retrieval.core.api.model.review.NeighborList;
import io.effective.retrieval.core.api.model.review.NeighborhoodSection;
import io.effective.retrieval.core.api.model.review.ResolvedTarget;
import io.effective.retrieval.core.api.model.review.Resolution;
import io.effective.retrieval.core.api.model.review.ReviewBounds;
import io.effective.retrieval.core.api.model.review.ReviewDiagnostic;
import io.effective.retrieval.core.api.model.review.ReviewMeta;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.SmellsSection;
import io.effective.retrieval.core.api.model.review.StructureRef;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.api.model.review.TargetReview;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 212 (RC1a): exact wire-shape assertions for {@link ReviewPacketWire#toWire} — the two-zone
 * envelope, the absent-advisory contract, the confidence-name serialization, and the fixed-point byte stamp.
 */
class ReviewPacketWireTest {

    private static Evidence ev() {
        return new Evidence("test", "Foo.java", 10, 12, "snippet", "fixture", Confidence.EXACT);
    }

    private static ReviewPacket buildPacket() {
        StructureRef structure = new StructureRef("java.class:Foo", "java.class", "com.x.Foo", "Foo.java", 1,
                List.of(new MemberRef("java.method:bar", "bar", "java.method", 5)), false, 0);
        NeighborList callers = new NeighborList(
                List.of(new Neighbor("java.method:caller", "java.method", "caller", Confidence.EXACT,
                        List.of(ev()))), false, 0, "");
        NeighborhoodSection neighborhood =
                new NeighborhoodSection(callers, NeighborList.empty(), List.of());
        ImpactSection impact = new ImpactSection(
                List.of(new ImpactRef("java.method:dep", "java.method", 1, List.of(ev()))), false, 0, "");
        CoverageSection coverage = new CoverageSection("ok", "covered_by",
                List.of(new CoverageRef("test.junit.method:t", "test.junit.method",
                        CoverageRef.CALL_EVIDENCE, Confidence.EXACT,
                        List.of(ev()))), List.of(), 1, 0, false, false, 0, "");
        TargetReview review = new TargetReview("java.method:bar", structure, neighborhood, impact, coverage,
                SmellsSection.unavailable());
        ResolvedTarget resolved = ResolvedTarget.resolved(
                new ReviewTarget("java.method:bar", TargetKind.ARTIFACT_ID), "java.method:bar",
                Resolution.EXACT);
        ReviewMeta meta = new ReviewMeta(ReviewMeta.TOOL, "code-reviewer",
                new GenerationInfo("agen", "ggen", "CURRENT", null, null),
                GenerationFreshnessState.CURRENT, List.of(resolved), List.of(),
                new ReviewBounds(50, 25, 32768, 0), false, null, Confidence.EXACT,
                List.of(ReviewDiagnostic.info("smells.detector_unavailable", "no detector")));
        DeterministicZone zone =
                new DeterministicZone("deterministic", "generation-ggen", List.of(review), List.of());
        return ReviewPacketWire.withStampedByteSize(new ReviewPacket(meta, zone));
    }

    @Test
    void wireHasExactlyTheTwoZonesAndNoAdvisoryKey() {
        Map<String, Object> wire = ReviewPacketWire.toWire(buildPacket());
        assertThat(wire).containsOnlyKeys("meta", "deterministic");
    }

    @Test
    void metaSerializesEnumsAsNamesAndGenerationFields() {
        @SuppressWarnings("unchecked")
        Map<String, Object> meta = (Map<String, Object>) ReviewPacketWire.toWire(buildPacket()).get("meta");
        assertThat(meta.get("freshness")).isEqualTo("CURRENT");
        assertThat(meta.get("responseConfidence")).isEqualTo("EXACT");
        @SuppressWarnings("unchecked")
        Map<String, Object> generation = (Map<String, Object>) meta.get("generation");
        assertThat(generation).containsEntry("artifactGenerationId", "agen")
                .containsEntry("graphGenerationId", "ggen");
    }

    @Test
    void deterministicZoneCarriesProvenanceAndProjectedSections() {
        @SuppressWarnings("unchecked")
        Map<String, Object> det =
                (Map<String, Object>) ReviewPacketWire.toWire(buildPacket()).get("deterministic");
        assertThat(det.get("provenance")).isEqualTo("deterministic");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> targets = (List<Map<String, Object>>) det.get("targets");
        assertThat(targets).hasSize(1);
        Map<String, Object> t = targets.get(0);
        assertThat(t).containsKeys("artifactId", "structure", "neighborhood", "impact", "coverage", "smells");
        assertThat(t.get("artifactId")).isEqualTo("java.method:bar");
    }

    @Test
    void byteStampConvergesAndEqualsMeasuredWireSize() {
        ReviewPacket packet = buildPacket();
        assertThat(packet.meta().bounds().serializedByteSize())
                .isEqualTo(ReviewPacketWire.serializedWireSize(packet))
                .isPositive();
    }

    @Test
    void populatedSmellsSectionSerializesFindingsVerbatimAndDetectorAvailableTrue() {
        // Feature 225 (AC6): a smells section with detector-produced findings serializes `findings` (the maps
        // verbatim) + `detectorAvailable:true`.
        Map<String, Object> hub = new java.util.LinkedHashMap<>();
        hub.put("smellId", "dependency.hub:java.method:bar");
        hub.put("smellKind", "dependency.hub");
        hub.put("artifactId", "java.method:bar");
        hub.put("severity", "info");
        hub.put("metrics", Map.of("afferent", 3, "efferent", 1));
        // A cycle finding so the load-bearing `evidence` (cycle path list) + `explanation` round-trip verbatim.
        Map<String, Object> cycle = new java.util.LinkedHashMap<>();
        cycle.put("smellId", "dependency.cycle:java.method:bar");
        cycle.put("smellKind", "dependency.cycle");
        cycle.put("artifactId", "java.method:bar");
        cycle.put("severity", "warning");
        cycle.put("metrics", Map.of("cycleLength", 3));
        cycle.put("evidence", List.of("modA", "modB", "modA"));
        cycle.put("explanation", "Module 'modA' participates in a dependency cycle.");
        TargetReview review = new TargetReview("java.method:bar", null, null, null, null,
                new SmellsSection(List.of(cycle, hub), true));
        ReviewMeta meta = new ReviewMeta(ReviewMeta.TOOL, "code-reviewer",
                new GenerationInfo("agen", "ggen", "CURRENT", null, null),
                GenerationFreshnessState.CURRENT, List.of(), List.of(),
                new ReviewBounds(50, 25, 32768, 0), false, null, Confidence.EXACT, List.of());
        ReviewPacket packet = ReviewPacketWire.withStampedByteSize(new ReviewPacket(meta,
                new DeterministicZone("deterministic", "generation-ggen", List.of(review), List.of())));

        @SuppressWarnings("unchecked")
        Map<String, Object> det = (Map<String, Object>) ReviewPacketWire.toWire(packet).get("deterministic");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> targets = (List<Map<String, Object>>) det.get("targets");
        @SuppressWarnings("unchecked")
        Map<String, Object> smells = (Map<String, Object>) targets.get(0).get("smells");
        assertThat(smells.get("detectorAvailable")).isEqualTo(true);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> findings = (List<Map<String, Object>>) smells.get("findings");
        assertThat(findings).containsExactly(cycle, hub); // verbatim, order + evidence + explanation preserved
        assertThat(findings.get(0).get("evidence")).isEqualTo(List.of("modA", "modB", "modA"));
    }

    @Test
    void confidenceRankOrdersExactManualAboveInferredAboveHeuristic() {
        assertThat(ReviewPacketWire.confidenceRank(Confidence.EXACT)).isZero();
        assertThat(ReviewPacketWire.confidenceRank(Confidence.MANUAL)).isZero();
        assertThat(ReviewPacketWire.confidenceRank(Confidence.INFERRED)).isEqualTo(1);
        assertThat(ReviewPacketWire.confidenceRank(Confidence.HEURISTIC)).isEqualTo(2);
        assertThat(ReviewPacketWire.confidenceRank(null)).isEqualTo(2);
    }
}
