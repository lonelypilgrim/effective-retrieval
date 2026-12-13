package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 343 — GOLDEN A (form) and GOLDEN B (must/may) on the {@code impact} surface, end to end through
 * {@code RetrievalService.impact}.
 *
 * <h2>The anti-vacuity rule every case here obeys (SC-011)</h2>
 *
 * <p>Every ABSENCE assertion is paired, in this class, with a widen-ON counterpart at <b>identical</b>
 * {@code maxDepth} / {@code maxResults} / {@code maxResponseSize} in which the dropped id is PRESENT.
 * Without that witness the absence assertion still passes with the filter deleted — the edge was merely
 * past a cap — and SC-003/SC-004 would prove nothing. This is a required property of the golden, not a
 * nicety, so the bounds are held in one constant and reused rather than restated per call.
 *
 * <h2>Why two goldens rather than one (FR-007/TQ-006)</h2>
 *
 * <p>A single "strict mode" golden would pass with the two filters shipped as one boolean. Golden A must
 * not move when {@code includeMay} is toggled, and Golden B must not move when {@code includeMentions} is
 * — that independence is asserted explicitly.
 */
class CallsFacetImpactGoldenTest {

    private static final String SUBJECT = "java.method:fixture.Subject#handle";

    // The SC-011 bound triple. Identical for the default and widened arms of every pair below.
    private static final int MAX_DEPTH = 4;
    private static final int MAX_RESULTS = 50;
    private static final int MAX_RESPONSE_SIZE = 65536;

    // ---- GOLDEN A — the FORM axis ----------------------------------------------------------------

    @Test
    @DisplayName("Golden A: the default walk keeps 243/244/246-shaped direct hops and drops the 245 method-ref")
    void goldenAFormDefault(@TempDir Path root) {
        ImpactResult result = impact(root, defaults());

        assertThat(ids(result))
                .as("every bytecode-recovered DIRECT caller survives — #161's DIRECT-as-worded would have "
                        + "deleted the whole 243/244/246 recall programme from this surface")
                .contains("java.method:fixture.BroadMintCaller",
                        "java.method:fixture.LambdaBodyCaller",
                        "java.method:fixture.RecallMintCaller",
                        "java.constructor:fixture.CtorCaller");
        assertThat(ids(result))
                .as("the method-reference caller is the ONE the form axis drops")
                .doesNotContain("java.method:fixture.MethodRefCaller");
    }

    @Test
    @DisplayName("Golden A witness: includeMentions restores the method-ref hop at IDENTICAL bounds")
    void goldenAFormWidenedWitness(@TempDir Path root) {
        ImpactResult result = impact(root, defaults().withIncludeMentions(true));

        assertThat(ids(result))
                .as("the dropped id IS present under the widen at the same depth/results/size — this is "
                        + "what makes the absence above a filter result rather than a cap result")
                .contains("java.method:fixture.MethodRefCaller");
        // And the direct hops did not move.
        assertThat(ids(result)).contains("java.method:fixture.BroadMintCaller",
                "java.method:fixture.LambdaBodyCaller", "java.method:fixture.RecallMintCaller");
    }

    @Test
    @DisplayName("Golden A is independent: toggling includeMay does not change the method-ref verdict")
    void togglingIncludeMayDoesNotMoveGoldenA(@TempDir Path root) {
        // The form axis's answer for the method-ref caller must be identical under both band postures.
        assertThat(ids(impact(root, defaults())))
                .doesNotContain("java.method:fixture.MethodRefCaller");
        assertThat(ids(impact(root, defaults().withIncludeMay(true))))
                .as("includeMay must not smuggle the method-ref hop back in")
                .doesNotContain("java.method:fixture.MethodRefCaller");
        assertThat(ids(impact(root, defaults().withIncludeMentions(true))))
                .contains("java.method:fixture.MethodRefCaller");
        assertThat(ids(impact(root, defaults().withIncludeMentions(true).withIncludeMay(true))))
                .contains("java.method:fixture.MethodRefCaller");
        // ...and with the form widen ON but the band widen OFF, the `may` hop is still gone. A single
        // strict/lenient boolean would fail exactly here.
        assertThat(ids(impact(root, defaults().withIncludeMentions(true))))
                .doesNotContain("java.method:fixture.FallbackCaller");
    }

    // ---- GOLDEN B — the MUST/MAY axis ------------------------------------------------------------

    @Test
    @DisplayName("Golden B: the default walk drops the declaring-class-fallback caller")
    void goldenBBandDefault(@TempDir Path root) {
        ImpactResult result = impact(root, defaults());

        assertThat(ids(result))
                .as("a CLASS_FALLBACK `calls` caller is `may` and is dropped by default")
                .doesNotContain("java.method:fixture.FallbackCaller");
        assertThat(ids(result))
                .as("every EXACT_MEMBER caller survives, including the candidateCount==0 bytecode ones "
                        + "#170's cardinality rule would have labelled may")
                .contains("java.method:fixture.RecallMintCaller", "java.method:fixture.ExactCaller");
    }

    @Test
    @DisplayName("Golden B witness: includeMay restores the fallback hop at IDENTICAL bounds")
    void goldenBBandWidenedWitness(@TempDir Path root) {
        ImpactResult result = impact(root, defaults().withIncludeMay(true));

        assertThat(ids(result)).contains("java.method:fixture.FallbackCaller");
        assertThat(ids(result)).contains("java.method:fixture.RecallMintCaller",
                "java.method:fixture.ExactCaller");
    }

    @Test
    @DisplayName("Golden B is independent: toggling includeMentions does not restore the may hop")
    void togglingIncludeMentionsDoesNotMoveGoldenB(@TempDir Path root) {
        assertThat(ids(impact(root, defaults().withIncludeMay(true))))
                .as("includeMay alone restores the fallback caller and NOT the method-ref caller")
                .contains("java.method:fixture.FallbackCaller")
                .doesNotContain("java.method:fixture.MethodRefCaller");
    }

    // ---- SC-005 / FR-012 on the served surface ---------------------------------------------------

    @Test
    @DisplayName("SC-005: overrides-only dependents survive includeMay = false on the SERVED impact call")
    void overridesOnlyDependentsSurviveOnTheServedSurface(@TempDir Path root) {
        // Asserted at the seam in retrieval-graph-snapshot too, but this is the cell that catches a WIRING
        // mistake in ImpactReadModel — e.g. threading includeMay into allowedLinkTypes, which would switch
        // the union's overrides expansion off entirely and take the polymorphic fan-out with it.
        ImpactResult result = impact(root, defaults());

        assertThat(ids(result))
                .as("the override METHOD and the caller reached through it are overrides-driven members; "
                        + "no `calls` fields filter has authority over them (FR-012)")
                .contains("java.method:fixture.Overrider#handle", "java.method:fixture.OverrideCaller");
        // Same ids under every posture — the membership is invariant, not merely present once.
        for (RetrievalControls posture : List.of(defaults(), defaults().withIncludeMay(true),
                defaults().withIncludeMentions(true),
                defaults().withIncludeMentions(true).withIncludeMay(true))) {
            assertThat(ids(impact(root, posture)))
                    .contains("java.method:fixture.Overrider#handle", "java.method:fixture.OverrideCaller");
        }
    }

    // ---- SC-010 fail-open on the served surface --------------------------------------------------

    @Test
    @DisplayName("SC-010: an UNLABELLED caller survives the default served impact call")
    void unlabelledCallerSurvivesTheServedDefault(@TempDir Path root) {
        ImpactResult result = impact(root, defaults());

        assertThat(ids(result))
                .as("a pre-343 link carries neither key; absence is unlabelled, never read as not-must")
                .contains("java.method:fixture.UnlabelledCaller");
        assertThat(ids(result))
                .as("and a link labelled on only ONE axis is kept on the axis it is unlabelled on")
                .contains("java.method:fixture.FormOnlyCaller", "java.method:fixture.BandOnlyCaller");
    }

    // ---- RC-006 / PI-3: the filter is a scope, not an exhausted budget ---------------------------

    @Test
    @DisplayName("PI-3: dropping may / method-ref hops must NOT raise impact.search_budget_exhausted")
    void filteredHopsDoNotRaiseTheBudgetDiagnostic(@TempDir Path root) {
        // The diagnostic is raised HERE, in ImpactReadModel, from the union's node budget — which is why
        // this assertion lives on the golden and not in the graph-snapshot ordering test. Conflating a
        // caller-chosen scope with an exhausted budget would tell an agent the index is short when the
        // caller merely asked a narrower question.
        ImpactResult result = impact(root, defaults());

        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("impact.search_budget_exhausted");
        // The widened arm, at identical bounds, is likewise clean — so the absence above is not an
        // artefact of the default arm returning fewer hops.
        assertThat(impact(root, defaults().withIncludeMentions(true).withIncludeMay(true)).diagnostics())
                .extracting(Diagnostic::code).doesNotContain("impact.search_budget_exhausted");
    }

    // ---- fixture ---------------------------------------------------------------------------------

    private static RetrievalControls defaults() {
        RetrievalControls base = RetrievalControls.defaults();
        return new RetrievalControls(base.minScore(), MAX_RESULTS, MAX_RESPONSE_SIZE, base.maxHops(),
                MAX_DEPTH, base.bm25MaxCandidates(), base.includeLowConfidence(), java.util.Set.of(),
                java.util.Set.of(), base.detailLevel());
    }

    private static List<String> ids(ImpactResult result) {
        return result.impacted().stream().map(ImpactHop::artifactId).toList();
    }

    private ImpactResult impact(Path root, RetrievalControls controls) {
        return service(root).impact(new ImpactQuery(SUBJECT, controls, null));
    }

    /**
     * One subject, one caller per interesting facet shape.
     *
     * <p>Every caller is at hop 1 and every id is distinct, so an absence can only be a filter decision:
     * there is no ordering, no truncation and no depth interaction to hide behind.
     */
    private RetrievalService service(Path root) {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        artifacts.add(artifact(SUBJECT, "java.method", "Subject"));

        // KEPT by default — all `direct` + `must`, one per bytecode/heuristic lane shape.
        caller(artifacts, links, "java.method:fixture.ExactCaller", "java.method", "direct", "must");
        caller(artifacts, links, "java.method:fixture.RecallMintCaller", "java.method", "direct", "must");
        caller(artifacts, links, "java.method:fixture.BroadMintCaller", "java.method", "direct", "must");
        caller(artifacts, links, "java.method:fixture.LambdaBodyCaller", "java.method", "direct", "must");
        caller(artifacts, links, "java.constructor:fixture.CtorCaller", "java.constructor", "direct", "must");
        // DROPPED by the form axis only.
        caller(artifacts, links, "java.method:fixture.MethodRefCaller", "java.method", "method-ref", "must");
        // DROPPED by the band axis only.
        caller(artifacts, links, "java.method:fixture.FallbackCaller", "java.method", "direct", "may");
        // SC-010 fail-open rows.
        caller(artifacts, links, "java.method:fixture.UnlabelledCaller", "java.method", null, null);
        caller(artifacts, links, "java.method:fixture.FormOnlyCaller", "java.method", "direct", null);
        caller(artifacts, links, "java.method:fixture.BandOnlyCaller", "java.method", null, "must");

        // SC-005 / FR-012: a dependent reachable ONLY through the overrides hierarchy. `Overrider#handle`
        // overrides the subject; `OverrideCaller` calls the OVERRIDE, not the subject. Neither is a `calls`
        // edge into the subject, so no facet filter may touch them.
        artifacts.add(artifact("java.method:fixture.Overrider#handle", "java.method", "Overrider"));
        links.add(plainLink("java.method:fixture.Overrider#handle", SUBJECT, "overrides"));
        caller(artifacts, links, "java.method:fixture.OverrideCaller", "java.method", "direct", "must",
                "java.method:fixture.Overrider#handle");

        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, "generation-1");
        GraphSnapshotStore store = new GraphSnapshotStore();
        store.save(IndexingCoordinator.graphSnapshotPath(root),
                store.build("generation-1", "generation-1", artifacts, links));
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        manifestStore.save(IndexingCoordinator.manifestPath(root),
                new IndexingManifest("generation-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-08-15T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), store, manifestStore, root);
    }

    private static void caller(List<Artifact> artifacts, List<Link> links, String id, String kind,
            String form, String band) {
        caller(artifacts, links, id, kind, form, band, SUBJECT);
    }

    private static void caller(List<Artifact> artifacts, List<Link> links, String id, String kind,
            String form, String band, String targetId) {
        artifacts.add(artifact(id, kind, id.substring(id.lastIndexOf('.') + 1)));
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("callKind", "method");
        fields.put("candidateCount", 1);
        if (form != null) {
            fields.put("invocationForm", form);
        }
        if (band != null) {
            fields.put("targetResolution", band);
        }
        Evidence ev = new Evidence("fixture", "src/link.java", 1, 1, "calls", "fixture", Confidence.EXACT);
        links.add(new Link(id + "|calls|" + targetId, id, targetId, "calls", Confidence.EXACT, "fixture",
                Map.copyOf(fields), "fixture", "generation-1", List.of(ev)));
    }

    private static Link plainLink(String from, String to, String type) {
        Evidence ev = new Evidence("fixture", "src/link.java", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(from + "|" + type + "|" + to, from, to, type, Confidence.EXACT, "fixture",
                Map.of(), "fixture", "generation-1", List.of(ev));
    }

    private static Artifact artifact(String id, String kind, String name) {
        Evidence ev = new Evidence("fixture", "src/fixture/" + name + ".java", 1, 1, name, "fixture",
                Confidence.EXACT);
        return new Artifact(id, kind, "fixture", name, "fixture." + name, "summary " + name,
                "search " + name, "src/fixture/" + name + ".java:L1-L9", Map.of(), "fixture",
                "generation-1", List.of(ev));
    }
}
