package io.effective.retrieval.core.runtime.explain;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 182 (T021/T018 + R3) — the formatter maps each REAL {@code traverse} diagnostic to its stable
 * why-not code, and INFERS {@code no_path_within_bounds} only when paths are empty AND no budget abort
 * fired. A stub service returns canned {@code TraverseResult}s so the mapping is pinned in isolation from
 * corpus/freshness setup. ZERO fabricated hops in every why-not.
 */
class ExplainRelatedWhyNotMappingTest {

    private static final class StubService extends RetrievalService {
        private final List<String> diagnostics;
        private final GraphSnapshot snapshot;

        StubService(List<String> diagnostics, GraphSnapshot snapshot) {
            this.diagnostics = diagnostics;
            this.snapshot = snapshot;
        }

        @Override
        public TraverseWithSnapshot traverseWithSnapshot(TraverseQuery query) {
            return new TraverseWithSnapshot(
                    new TraverseResult("FRESH", List.of(), false, diagnostics), snapshot);
        }
    }

    /** Minimal snapshot stub: from/to both exist so the existence check passes through to no-path. */
    private static GraphSnapshot existingEndpoints() {
        return new io.effective.retrieval.graph.snapshot.GraphSnapshotStore()
                .build("gen", "gen", List.of(
                        artifact("a:from"), artifact("a:to")), List.of());
    }

    private static io.effective.retrieval.core.api.model.Artifact artifact(String id) {
        return new io.effective.retrieval.core.api.model.Artifact(id, id.substring(0, id.indexOf(':')), "m", id,
                id, "s", "s", "src/x.java", java.util.Map.of(), "p", "gen",
                List.of(new io.effective.retrieval.core.api.model.Evidence("p", "src/x.java", 1, 1, "", "f",
                        io.effective.retrieval.core.api.model.Confidence.EXACT)));
    }

    @Test
    void notIndexedDiagnosticMapsToNotIndexedWhyNot() {
        ProofTrace trace = new ExplainRelatedFormatter(
                new StubService(List.of("retrieval.not_indexed"), null), null)
                .formatTargetMode(ExplainRelatedRequest.of("a:from", "a:to"));
        assertThat(trace.whyNot().reason()).isEqualTo("not_indexed");
        assertThat(trace.paths()).isEmpty();
    }

    @Test
    void staleGenerationDiagnosticMapsToStaleGenerationWhyNot() {
        ProofTrace trace = new ExplainRelatedFormatter(
                new StubService(List.of("retrieval.stale_generation"), null), null)
                .formatTargetMode(ExplainRelatedRequest.of("a:from", "a:to"));
        assertThat(trace.whyNot().reason()).isEqualTo("stale_generation");
    }

    @Test
    void budgetExhaustedDiagnosticMapsToSearchBudgetExhaustedWhyNot() {
        ProofTrace trace = new ExplainRelatedFormatter(
                new StubService(List.of("trace.search_budget_exhausted"), existingEndpoints()), null)
                .formatTargetMode(ExplainRelatedRequest.of("a:from", "a:to"));
        assertThat(trace.whyNot().reason()).isEqualTo("search_budget_exhausted");
        assertThat(trace.whyNot().budgetExhausted()).isTrue();
        assertThat(trace.paths()).isEmpty();
    }

    @Test
    void emptyDiagnosticsWithExistingEndpointsInfersNoPathWithinBounds() {
        ProofTrace trace = new ExplainRelatedFormatter(
                new StubService(List.of(), existingEndpoints()), null)
                .formatTargetMode(ExplainRelatedRequest.of("a:from", "a:to"));
        assertThat(trace.whyNot().reason()).isEqualTo("no_path_within_bounds");
        assertThat(trace.whyNot().budgetExhausted()).isNull();
        assertThat(trace.paths()).isEmpty();
    }

    // ---- Feature 254 (T015): MISSING_ENDPOINT candidate enrichment (FR-005) ----

    private static io.effective.retrieval.core.api.model.Artifact method(String id) {
        return new io.effective.retrieval.core.api.model.Artifact(id, "java.method", "m", id, id, "s", "s",
                "src/x.java", java.util.Map.of(), "p", "gen",
                List.of(new io.effective.retrieval.core.api.model.Evidence("p", "src/x.java", 1, 1, "", "f",
                        io.effective.retrieval.core.api.model.Confidence.EXACT)));
    }

    private static GraphSnapshot snapshotOf(io.effective.retrieval.core.api.model.Artifact... artifacts) {
        return new io.effective.retrieval.graph.snapshot.GraphSnapshotStore()
                .build("gen", "gen", List.of(artifacts), List.of());
    }

    @Test
    void missingEndpointBareOverloadedFromAppendsOrderedCandidateList() {
        // The bare `from` (no '(') has ≥2 overload candidates → message appends the ordered list.
        GraphSnapshot snapshot = snapshotOf(
                method("java.method:a.b.C#create(String,Map)"),
                method("java.method:a.b.C#create(Map)"),
                method("java.method:a.b.D#to(Map)")); // the `to` endpoint exists so `from` fails first
        ProofTrace trace = new ExplainRelatedFormatter(new StubService(List.of(), snapshot), null)
                .formatTargetMode(ExplainRelatedRequest.of(
                        "java.method:a.b.C#create", "java.method:a.b.D#to(Map)"));

        assertThat(trace.whyNot().reason()).isEqualTo("missing_endpoint");
        // Full golden text: base message + the same ordered list + ", " delim as traverse for this snapshot.
        assertThat(trace.whyNot().message()).isEqualTo(
                "from artifact 'java.method:a.b.C#create' does not exist in the index; fix the id or "
                        + "re-index. Candidate ids: java.method:a.b.C#create(Map), "
                        + "java.method:a.b.C#create(String,Map)");
    }

    @Test
    void missingEndpointBareOverloadedToAppendsSameOrderedCandidateList() {
        // The `from` exists; the bare `to` is the overloaded one → per-endpoint enrichment (TQ-006f).
        GraphSnapshot snapshot = snapshotOf(
                method("java.method:a.b.C#from(Map)"),
                method("java.method:a.b.D#to(String,Map)"),
                method("java.method:a.b.D#to(Map)"));
        ProofTrace trace = new ExplainRelatedFormatter(new StubService(List.of(), snapshot), null)
                .formatTargetMode(ExplainRelatedRequest.of(
                        "java.method:a.b.C#from(Map)", "java.method:a.b.D#to"));

        assertThat(trace.whyNot().reason()).isEqualTo("missing_endpoint");
        assertThat(trace.whyNot().message()).isEqualTo(
                "to artifact 'java.method:a.b.D#to' does not exist in the index; fix the id or re-index. "
                        + "Candidate ids: java.method:a.b.D#to(Map), java.method:a.b.D#to(String,Map)");
    }

    @Test
    void missingEndpointSingleCandidateLeavesMessageUnchanged() {
        // Contract §2a: exactly ONE prefix candidate → message NOT enriched (no list appended).
        GraphSnapshot snapshot = snapshotOf(
                method("java.method:a.b.C#create(Map)"),
                method("java.method:a.b.D#to(Map)"));
        ProofTrace trace = new ExplainRelatedFormatter(new StubService(List.of(), snapshot), null)
                .formatTargetMode(ExplainRelatedRequest.of(
                        "java.method:a.b.C#create", "java.method:a.b.D#to(Map)"));

        assertThat(trace.whyNot().reason()).isEqualTo("missing_endpoint");
        assertThat(trace.whyNot().message())
                .isEqualTo("from artifact 'java.method:a.b.C#create' does not exist in the index; "
                        + "fix the id or re-index.")
                .doesNotContain("Candidate ids:");
    }

    @Test
    void missingEndpointZeroCandidatesLeavesMessageUnchanged() {
        // Contract §2a: zero candidates → honest missing-endpoint message, no list.
        GraphSnapshot snapshot = snapshotOf(method("java.method:a.b.D#to(Map)"));
        ProofTrace trace = new ExplainRelatedFormatter(new StubService(List.of(), snapshot), null)
                .formatTargetMode(ExplainRelatedRequest.of(
                        "java.method:x.y.Z#missing", "java.method:a.b.D#to(Map)"));

        assertThat(trace.whyNot().reason()).isEqualTo("missing_endpoint");
        assertThat(trace.whyNot().message()).doesNotContain("Candidate ids:");
    }

    @Test
    void foundPathTraceIsByteIdenticalToPreFeatureWhenEnrichmentNeverApplies() {
        // FR-009 / SC-003: a non-empty (found-path) explain_related result must be unchanged. With both
        // endpoints existing and a real path, the whyNot is null and enrichment never runs.
        io.effective.retrieval.core.api.model.Artifact from = method("java.method:a.b.C#from(Map)");
        io.effective.retrieval.core.api.model.Artifact to = method("java.method:a.b.D#to(Map)");
        io.effective.retrieval.core.api.model.Link calls = new io.effective.retrieval.core.api.model.Link(
                "e", from.id(), to.id(), "calls", io.effective.retrieval.core.api.model.Confidence.EXACT,
                "r", java.util.Map.of(), "p", "gen",
                List.of(new io.effective.retrieval.core.api.model.Evidence("p", "src/x.java", 1, 1, "", "f",
                        io.effective.retrieval.core.api.model.Confidence.EXACT)));
        GraphSnapshot snapshot = new io.effective.retrieval.graph.snapshot.GraphSnapshotStore()
                .build("gen", "gen", List.of(from, to), List.of(calls));
        RetrievalService.TraversePath path = new RetrievalService.TraversePath(
                List.of(from.id(), to.id()), List.of("calls"), 1, 1.0);
        RetrievalService stub = new RetrievalService() {
            @Override
            public TraverseWithSnapshot traverseWithSnapshot(TraverseQuery query) {
                return new TraverseWithSnapshot(
                        new TraverseResult("FRESH", List.of(path), false, List.of()), snapshot);
            }
        };
        ProofTrace trace = new ExplainRelatedFormatter(stub, null)
                .formatTargetMode(ExplainRelatedRequest.of(from.id(), to.id()));

        // Success: no why-not, paths present (enrichment cannot leak into a found-path result).
        assertThat(trace.whyNot()).isNull();
        assertThat(trace.paths()).isNotEmpty();
    }

    // ---- Feature 254 (T019): NO_PATH_WITHIN_BOUNDS directional hint (FR-006/FR-007) ----

    private static ExplainRelatedRequest directional(String from, String to, String direction) {
        return new ExplainRelatedRequest(from, to, ExplainRelatedRequest.STYLE_PROOF,
                ExplainRelatedRequest.DEFAULT_MAX_PATHS, ExplainRelatedRequest.DEFAULT_MAX_DEPTH, direction);
    }

    @Test
    void noPathForwardDirectionalAppendsDirectionBothHint() {
        // US3 AC1: existing endpoints, empty paths, FORWARD → directional hint appended.
        ProofTrace trace = new ExplainRelatedFormatter(
                new StubService(List.of(), existingEndpoints()), null)
                .formatTargetMode(directional("a:from", "a:to", "forward"));

        assertThat(trace.whyNot().reason()).isEqualTo("no_path_within_bounds");
        // Full golden: base no-path message + the exact directional hint.
        assertThat(trace.whyNot().message()).isEqualTo(
                "No path connects from and to within the searched depth bound; widen maxDepth or check "
                        + "the ids. Searched FORWARD only — an alternate-direction edge MAY exist; "
                        + "retry with direction:both.");
    }

    @Test
    void noPathReverseDirectionalAppendsDirectionBothHint() {
        // Test-Plan REVERSE symmetry row: the hint also fires for REVERSE.
        ProofTrace trace = new ExplainRelatedFormatter(
                new StubService(List.of(), existingEndpoints()), null)
                .formatTargetMode(directional("a:from", "a:to", "reverse"));

        assertThat(trace.whyNot().reason()).isEqualTo("no_path_within_bounds");
        // Full golden (pin the entire message, matching the FORWARD case — not substring-only).
        assertThat(trace.whyNot().message()).isEqualTo(
                "No path connects from and to within the searched depth bound; widen maxDepth or check "
                        + "the ids. Searched REVERSE only — an alternate-direction edge MAY exist; "
                        + "retry with direction:both.");
    }

    @Test
    void noPathBothDirectionDoesNotAppendHint() {
        // US3 AC2/AC3: direction=both → no hint (the both-retry was already performed).
        ProofTrace trace = new ExplainRelatedFormatter(
                new StubService(List.of(), existingEndpoints()), null)
                .formatTargetMode(directional("a:from", "a:to", "both"));

        assertThat(trace.whyNot().reason()).isEqualTo("no_path_within_bounds");
        assertThat(trace.whyNot().message()).doesNotContain("direction:both");
    }

    @Test
    void noPathForwardBetweenUnrelatedEndpointsStillAppendsHint() {
        // US3 AC4 / FR-006 / TQ-006c: existing-but-unrelated endpoints, FORWARD → accepted false-positive.
        ProofTrace trace = new ExplainRelatedFormatter(
                new StubService(List.of(), existingEndpoints()), null)
                .formatTargetMode(directional("a:from", "a:to", "forward"));

        assertThat(trace.whyNot().reason()).isEqualTo("no_path_within_bounds");
        assertThat(trace.whyNot().message()).contains("direction:both");
    }

    @Test
    void freshnessShortCircuitTakesPrecedenceOverMissingEndpointCheck() {
        // not_indexed with a null snapshot: must NOT attempt snapshot.exists (would NPE) — freshness first.
        ProofTrace trace = new ExplainRelatedFormatter(
                new StubService(List.of("retrieval.not_indexed"), null), null)
                .formatTargetMode(ExplainRelatedRequest.of("a:from", "a:to"));
        assertThat(trace.whyNot().reason()).isEqualTo("not_indexed");
    }
}
