package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CG2 (Feature 274, Phase 5) — the polymorphic caller union wired into the {@code impact} and {@code
 * traverse} REVERSE consumers via {@link RetrievalService}. Exact-membership integration (US2 AC1, FR-006),
 * {@code via=overrides}/INFERRED on the impact surface (RC-006/D6), traverse REVERSE caller maps +
 * overrides-waypoint path (US1 AC4/AC5/AC6, D6), FR-011 link-type scoping on all consumers, and the
 * single-implementor exact-membership lock (US2 AC3a). All EXACT assertions per TQ-003.
 */
class PolymorphicUnionIntegrationTest {

    @TempDir
    Path projectRoot;

    // Common fixture: interface Svc#m overridden by ImplA#m / ImplB#m ; callers Ca/Cb/Ci.
    private List<Artifact> multiImplArtifacts() {
        return List.of(
                method("java.method:p.Svc#m()"),
                method("java.method:p.ImplA#m()"),
                method("java.method:p.ImplB#m()"),
                method("java.method:p.Ca#run()"),
                method("java.method:p.Cb#run()"),
                method("java.method:p.Ci#run()"));
    }

    private List<Link> multiImplLinks() {
        return List.of(
                overrides("java.method:p.ImplA#m()", "java.method:p.Svc#m()"),
                overrides("java.method:p.ImplB#m()", "java.method:p.Svc#m()"),
                calls("java.method:p.Ca#run()", "java.method:p.ImplA#m()", Confidence.EXACT),
                calls("java.method:p.Cb#run()", "java.method:p.ImplB#m()", Confidence.EXACT),
                calls("java.method:p.Ci#run()", "java.method:p.Svc#m()", Confidence.HEURISTIC));
    }

    // ---- T025 (US2 AC1): impact IMPACT-mode exact membership + via/confidence ------------------------

    @Test
    void impactOnInterfaceMethodIncludesOverrideMethodsAndAllImplementorCallers() {
        RetrievalService service = indexed(multiImplArtifacts(), multiImplLinks());

        ImpactResult result = service.impact("java.method:p.Svc#m()");

        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactlyInAnyOrder(
                "java.method:p.ImplA#m()", "java.method:p.ImplB#m()",
                "java.method:p.Ca#run()", "java.method:p.Cb#run()", "java.method:p.Ci#run()");
        // Override METHODS reached via the hierarchy carry via=overrides + their stored overrides-edge conf.
        assertThat(hop(result, "java.method:p.ImplA#m()").linkType()).isEqualTo("overrides");
        assertThat(hop(result, "java.method:p.ImplA#m()").confidence()).isEqualTo(Confidence.EXACT);
        // Override-reached CALLERS carry via=overrides + INFERRED (pure-indirect, RC-006/FR-010).
        assertThat(hop(result, "java.method:p.Ca#run()").linkType()).isEqualTo("overrides");
        assertThat(hop(result, "java.method:p.Ca#run()").confidence()).isEqualTo(Confidence.INFERRED);
        // M's DIRECT caller carries via=calls + its extracted confidence.
        assertThat(hop(result, "java.method:p.Ci#run()").linkType()).isEqualTo("calls");
        assertThat(hop(result, "java.method:p.Ci#run()").confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    // ---- T025b (US2 AC3a): single-implementor impact exact membership -------------------------------

    @Test
    void singleImplementorImpactIsExactlyOverrideMethodPlusDirectCaller() {
        List<Artifact> artifacts = List.of(
                method("java.method:p.Svc#m()"),
                method("java.method:p.Impl#m()"),
                method("java.method:p.Cs#run()"));
        List<Link> links = List.of(
                overrides("java.method:p.Impl#m()", "java.method:p.Svc#m()"),
                calls("java.method:p.Cs#run()", "java.method:p.Svc#m()", Confidence.HEURISTIC));
        RetrievalService service = indexed(artifacts, links);

        ImpactResult result = service.impact("java.method:p.Svc#m()");

        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactlyInAnyOrder("java.method:p.Impl#m()", "java.method:p.Cs#run()");
    }

    // ---- T025a (US4 AC4 / D4): impact budget cutoff surfaces the honest diagnostic ------------------

    @Test
    void impactBudgetCutoffSurfacesSearchBudgetExhaustedDiagnostic() {
        // Many direct callers of Svc#m; a tiny node-visit budget forces truncation in the union.
        List<Artifact> artifacts = new java.util.ArrayList<>();
        List<Link> links = new java.util.ArrayList<>();
        artifacts.add(method("java.method:p.Svc#m()"));
        for (int i = 0; i < 10; i++) {
            String c = "java.method:p.C" + i + "#run()";
            artifacts.add(method(c));
            links.add(calls(c, "java.method:p.Svc#m()", Confidence.HEURISTIC));
        }
        RetrievalService service = indexed(artifacts, links).withTraceNodeBudget(3);

        ImpactResult result = service.impact("java.method:p.Svc#m()");

        assertThat(result.diagnostics()).extracting(io.effective.retrieval.core.api.model.Diagnostic::code)
                .contains("impact.search_budget_exhausted");
    }

    // ---- T026 (integration guard): no legacy member injection / no double-count ----------------------

    @Test
    void impactHasNoExtraOrDroppedMembersAndNoDoubleCount() {
        RetrievalService service = indexed(multiImplArtifacts(), multiImplLinks());

        ImpactResult result = service.impact("java.method:p.Svc#m()");

        // Exactly 5 members, each once (no downstream-callee extras, no union-member omissions, no dups).
        assertThat(result.impacted()).hasSize(5);
        assertThat(result.impacted()).extracting(ImpactHop::artifactId).doesNotHaveDuplicates();
    }

    // ---- T027 (US2 AC3/AC3b): validate_refactoring ↔ impact caller parity ---------------------------

    @Test
    void validateRefactoringCallerSetEqualsImpactCallerMembers() {
        // US2 AC3b (strict, Cursor-diff fold): the validate caller-domain set EQUALS the impact CALLER
        // members for the same subject (not merely a superset) — validate consumes the union without
        // narrowing OR widening. (Impact also reports the override METHODS ImplA#m/ImplB#m, which are not
        // caller-domain findings; the parity is over the CALLER members = direct + override-reached callers.)
        RetrievalService service = indexed(multiImplArtifacts(), multiImplLinks());

        var validation = service.validateRefactoring("java.method:p.Svc#m()",
                "signature-change", null, "m(int)", null, true);
        ImpactResult impact = service.impact("java.method:p.Svc#m()");

        java.util.Set<String> validateCallerIds = validation.findings().stream()
                .filter(f -> "java.caller".equals(f.domain()))
                .map(io.effective.retrieval.core.runtime.validate.Finding::dependentId)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        // The impact CALLER members = the impacted set minus the override METHODS (which are not callers).
        java.util.Set<String> impactCallerIds = impact.impacted().stream()
                .map(ImpactHop::artifactId)
                .filter(id -> id.endsWith("#run()")) // callers in this fixture are *#run(); methods are *#m()
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        assertThat(validateCallerIds).isEqualTo(impactCallerIds);
        assertThat(validateCallerIds).containsExactlyInAnyOrder("java.method:p.Ca#run()",
                "java.method:p.Cb#run()", "java.method:p.Ci#run()");
        // The documented membership split (FR-005 vs FR-006): impact ALSO includes the override METHODS,
        // which are NOT caller-domain validate findings (validate enumerates callers, not impacted methods).
        // Assert the split explicitly so the parity is airtight in BOTH directions.
        assertThat(impact.impacted()).extracting(ImpactHop::artifactId)
                .contains("java.method:p.ImplA#m()", "java.method:p.ImplB#m()");
        assertThat(validateCallerIds).doesNotContain("java.method:p.ImplA#m()", "java.method:p.ImplB#m()");
    }

    // ---- T028 (US1 AC4/AC5/AC6): traverse REVERSE caller maps + overrides-waypoint path --------------

    @Test
    void traverseReverseExposesPerCallerConfidenceViaAndOverridesWaypointPath() {
        RetrievalService service = indexed(multiImplArtifacts(), multiImplLinks());

        RetrievalService.TraverseResult result = service.traverse(new RetrievalService.TraverseQuery(
                "java.method:p.Svc#m()", null, 8, 20, Set.of(),
                RetrievalService.TraverseDirection.REVERSE));

        // Per-caller confidence: direct caller keeps extracted (HEURISTIC); pure-indirect = INFERRED.
        assertThat(result.callerConfidences())
                .containsEntry("java.method:p.Ci#run()", Confidence.HEURISTIC)
                .containsEntry("java.method:p.Ca#run()", Confidence.INFERRED)
                .containsEntry("java.method:p.Cb#run()", Confidence.INFERRED);
        // Per-caller via provenance.
        assertThat(result.callerVia())
                .containsEntry("java.method:p.Ci#run()", "calls")
                .containsEntry("java.method:p.Ca#run()", "overrides");
        // The pure-indirect caller's path threads M -> ImplA#m (overrides) -> Ca (calls).
        assertThat(result.paths()).anyMatch(p ->
                p.artifactIds().equals(List.of("java.method:p.Svc#m()", "java.method:p.ImplA#m()",
                        "java.method:p.Ca#run()"))
                        && p.linkTypes().equals(List.of("overrides", "calls")));
    }

    // ---- Cursor-diff fold: traverse REVERSE truncated stays honest after union append ---------------

    @Test
    void traverseReverseUnionAppendRespectsMaxPathsAndMarksTruncated() {
        RetrievalService service = indexed(multiImplArtifacts(), multiImplLinks());

        // maxPaths=1: the plain reverse walk + the union override-reached paths total > 1; the result must
        // be trimmed to 1 path AND marked truncated (never more paths than the limit with truncated=false).
        RetrievalService.TraverseResult result = service.traverse(new RetrievalService.TraverseQuery(
                "java.method:p.Svc#m()", null, 8, 1, Set.of(),
                RetrievalService.TraverseDirection.REVERSE));

        assertThat(result.paths()).hasSize(1);
        assertThat(result.truncated()).isTrue();
    }

    // ---- T029 (FR-011): {calls}-scope on all three consumers (impact/validate/traverse) --------------

    @Test
    void callsScopedImpactSkipsOverridesExpansion() {
        RetrievalService service = indexed(multiImplArtifacts(), multiImplLinks());
        ImpactResult result = service.impact(
                new ImpactQuery("java.method:p.Svc#m()", callsScopedControls(), null));

        // Only the direct caller (no override methods, no override-reached callers).
        assertThat(result.impacted()).extracting(ImpactHop::artifactId)
                .containsExactly("java.method:p.Ci#run()");
    }

    @Test
    void callsScopedTraverseReverseSkipsOverridesExpansion() {
        RetrievalService service = indexed(multiImplArtifacts(), multiImplLinks());

        RetrievalService.TraverseResult result = service.traverse(new RetrievalService.TraverseQuery(
                "java.method:p.Svc#m()", null, 8, 20, Set.of("calls"),
                RetrievalService.TraverseDirection.REVERSE));

        // The override-reached callers are absent; only the direct caller is in the via map.
        assertThat(result.callerVia()).containsOnlyKeys("java.method:p.Ci#run()");
        assertThat(result.paths()).noneMatch(p -> p.linkTypes().contains("overrides"));
    }

    // ---- helpers ------------------------------------------------------------------------------------

    private RetrievalControls callsScopedControls() {
        RetrievalControls d = RetrievalControls.defaults();
        return new RetrievalControls(d.minScore(), d.maxResults(), d.maxResponseSize(), d.maxHops(),
                d.maxDepth(), d.bm25MaxCandidates(), d.includeLowConfidence(), Set.of("calls"),
                d.intermediateKinds(), d.detailLevel(), d.queryFilters(), d.includeFuzzyMatches());
    }

    private ImpactHop hop(ImpactResult result, String id) {
        return result.impacted().stream().filter(h -> h.artifactId().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("no impacted hop " + id));
    }

    private RetrievalService indexed(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("generation-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-06-21T08:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private Artifact method(String id) {
        String name = id.substring(id.indexOf('#') + 1);
        String qn = id.substring(id.indexOf(':') + 1);
        String location = "src/main/java/" + qn.replace('.', '/').replace("#", "_") + ".java:L1-L3";
        Evidence evidence = new Evidence("cg2-test", "src/X.java", 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.method", "p", name, qn, "summary " + name, "search " + name + " " + qn,
                location, Map.of(), "cg2-test", "generation-1", List.of(evidence));
    }

    private Link calls(String source, String target, Confidence confidence) {
        return link(source, target, "calls", confidence);
    }

    private Link overrides(String source, String target) {
        return link(source, target, "overrides", Confidence.EXACT);
    }

    private Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("cg2-test", "src/X.java", 1, 1, type, "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "cg2-test", "generation-1", List.of(evidence));
    }
}
