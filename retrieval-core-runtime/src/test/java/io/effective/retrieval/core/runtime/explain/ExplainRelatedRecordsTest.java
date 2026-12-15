package io.effective.retrieval.core.runtime.explain;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 182 (T003) — field-accessor + null-collection-normalization contracts for the
 * presentation records, and the {@code style} default = {@code proof}.
 */
class ExplainRelatedRecordsTest {

    @org.junit.jupiter.api.Test
    void scopedInputIsNormalizedImmutableAndCompatibleWithTheOldConstructor() {
        var names = new java.util.HashSet<>(java.util.Set.of("calls", " calls ", "CUSTOM"));
        var request = new ExplainRelatedRequest("a", "b", null, 0, 0, null, names);
        names.clear();
        assertThat(request.allowedLinkTypes()).containsExactlyInAnyOrder("calls", "CUSTOM");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> request.allowedLinkTypes().add("extra"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(new ExplainRelatedRequest("a", "b", null, 0, 0, null).allowedLinkTypes()).isEmpty();
        assertThat(ExplainRelatedRequest.of("a", "b")).isEqualTo(
                new ExplainRelatedRequest("a", "b", null, 0, 0, null, java.util.Set.of()));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new ExplainRelatedRequest(
                "a", "b", null, 0, 0, null, java.util.Set.of("calls", " ")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requestDefaultsStyleToProofAndNormalizesBounds() {
        ExplainRelatedRequest req = ExplainRelatedRequest.of("from:a", "to:b");
        assertThat(req.from()).isEqualTo("from:a");
        assertThat(req.to()).isEqualTo("to:b");
        assertThat(req.style()).isEqualTo("proof");
        assertThat(req.maxPaths()).isEqualTo(3);
        assertThat(req.maxDepth()).isEqualTo(20);
        assertThat(req.direction()).isEqualTo("forward");
    }

    @Test
    void requestHonoursExplicitStyleAndBounds() {
        ExplainRelatedRequest req = new ExplainRelatedRequest("a", "b", "summary", 5, 7, "reverse");
        assertThat(req.style()).isEqualTo("summary");
        assertThat(req.maxPaths()).isEqualTo(5);
        assertThat(req.maxDepth()).isEqualTo(7);
        assertThat(req.direction()).isEqualTo("reverse");
    }

    @Test
    void proofHopNormalizesNullEvidenceRefsToEmpty() {
        ProofHop hop = new ProofHop("s", "calls", "t", "EXACT", null, null, false, null);
        assertThat(hop.evidenceRefs()).isEmpty();
        assertThat(hop.sourceId()).isEqualTo("s");
        assertThat(hop.targetId()).isEqualTo("t");
        assertThat(hop.linkType()).isEqualTo("calls");
        assertThat(hop.confidence()).isEqualTo("EXACT");
        assertThat(hop.registryMiss()).isFalse();
    }

    @Test
    void proofPathNormalizesNullHopsAndMixToEmpty() {
        ProofPath path = new ProofPath(null, 0, "EXACT", null, 1.0);
        assertThat(path.hops()).isEmpty();
        assertThat(path.confidenceMix()).isEmpty();
        assertThat(path.pathLength()).isZero();
        assertThat(path.aggregateBand()).isEqualTo("EXACT");
        assertThat(path.confidenceWeight()).isEqualTo(1.0);
    }

    @Test
    void proofTraceNormalizesNullCollectionsToEmpty() {
        ProofTrace trace = new ProofTrace("a", "b", "gen-1", "FRESH", "proof",
                null, null, null, false, null);
        assertThat(trace.paths()).isEmpty();
        assertThat(trace.evidencePacket()).isEmpty();
        assertThat(trace.diagnostics()).isEmpty();
        assertThat(trace.whyNot()).isNull();
        assertThat(trace.from()).isEqualTo("a");
        assertThat(trace.to()).isEqualTo("b");
        assertThat(trace.generationId()).isEqualTo("gen-1");
        assertThat(trace.freshness()).isEqualTo("FRESH");
        assertThat(trace.style()).isEqualTo("proof");
    }

    @Test
    void recordsAreImmutableDefensiveCopies() {
        java.util.List<String> refs = new java.util.ArrayList<>(List.of("ev-1"));
        ProofHop hop = new ProofHop("s", "calls", "t", "EXACT", null, null, false, refs);
        refs.add("ev-2"); // mutate the source list AFTER construction
        assertThat(hop.evidenceRefs()).containsExactly("ev-1"); // copy is unaffected
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> hop.evidenceRefs().add("x"))
                .isInstanceOf(UnsupportedOperationException.class);

        java.util.Map<String, Integer> mix = new LinkedHashMap<>();
        mix.put("EXACT", 2);
        ProofPath path = new ProofPath(List.of(hop), 1, "EXACT", mix, 1.0);
        mix.put("EXACT", 99); // mutate source map after construction
        assertThat(path.confidenceMix()).containsEntry("EXACT", 2);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> path.confidenceMix().put("EXACT", 0))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void requestClampsNonPositiveBoundsAndBlankStyleToDefaults() {
        ExplainRelatedRequest req = new ExplainRelatedRequest("a", "b", "  ", 0, -5, "  ");
        assertThat(req.style()).isEqualTo("proof");
        assertThat(req.maxPaths()).isEqualTo(3);
        assertThat(req.maxDepth()).isEqualTo(20);
        assertThat(req.direction()).isEqualTo("forward");
    }

    @Test
    void proofTraceCarriesPathsEvidenceAndWhyNot() {
        EvidenceRecord ev = new EvidenceRecord("ev-1", "a", "src/A.java", 3, 5, "calls", "EXACT",
                "java-source", null, null);
        Map<String, Integer> mix = new LinkedHashMap<>();
        mix.put("EXACT", 1);
        ProofHop hop = new ProofHop("a", "calls", "b", "EXACT", "desc", "EXACT", false, List.of("ev-1"));
        ProofPath path = new ProofPath(List.of(hop), 1, "EXACT", mix, 1.0);
        WhyNot whyNot = new WhyNot("no_path_within_bounds", "no path", "a", "b", 20, null);
        ProofTrace trace = new ProofTrace("a", "b", "gen-1", "FRESH", "proof",
                List.of(path), null, List.of(ev), false, List.of("diag"));
        assertThat(trace.paths()).hasSize(1);
        assertThat(trace.paths().get(0).hops()).containsExactly(hop);
        assertThat(trace.evidencePacket()).containsExactly(ev);
        assertThat(trace.diagnostics()).containsExactly("diag");
        // whyNot independently constructible
        assertThat(whyNot.reason()).isEqualTo("no_path_within_bounds");
        assertThat(whyNot.searchedDepth()).isEqualTo(20);
    }
}
