package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.StructuralPlausibilityRule;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.StructuralPlausibilityRegistry;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

/**
 * Feature 337 (T018–T021, SC-001/SC-004/SC-008) — the four constrained surfaces stop asserting absence
 * on an implausible generation, and keep asserting it everywhere else.
 *
 * <p><strong>The wiring discriminator is the point of this class.</strong> The obvious implementation —
 * "suppress honest zeros whenever freshness is PARTIAL" — passes every suppression cell below and is
 * WRONG: {@code PARTIAL} is also produced by generation drift, a missing Lucene generation, and missing
 * index pieces, none of which say anything about graph shape. {@link #driftAloneKeepsTheHonestZero()}
 * is the cell that separates the two implementations, and it is the reason FR-003 keys off the
 * presence of {@code index.implausible_histogram} rather than off the freshness string.
 */
class NegativeClaimSuppressionTest {

    private static final String ORIGIN = "java.class:fixture.Origin";
    private static final String IMPLAUSIBLE = IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM;

    private static final String CALLER = "java.class:fixture.Caller";

    /** An origin with NO dependents — the honest-zero shape most arms exercise. */
    private static RetrievalService serviceWith(Path projectRoot, Map<String, Integer> kindCounts,
            Map<String, Integer> linkTypeCounts) {
        return serviceWith(projectRoot, kindCounts, linkTypeCounts, false);
    }

    private static RetrievalService serviceWith(Path projectRoot, Map<String, Integer> kindCounts,
            Map<String, Integer> linkTypeCounts, boolean withDependent) {
        Artifact origin = artifact(ORIGIN, "Origin");
        List<Artifact> artifacts = withDependent
                ? List.of(origin, artifact(CALLER, "Caller"))
                : List.of(origin);
        List<Link> links = withDependent ? List.of(callsLink(CALLER, ORIGIN)) : List.of();

        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        int artifactCount = kindCounts.values().stream().mapToInt(Integer::intValue).sum();
        int linkCount = linkTypeCounts.values().stream().mapToInt(Integer::intValue).sum();
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("generation-1", artifactCount, kindCounts, List.of(), List.of(),
                        List.of(), "2026-08-14T00:00:00Z", Map.of(), Map.of(), linkCount, linkTypeCounts,
                        List.of(), 0L));

        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot)
                .withStructuralPlausibilityRegistry(
                        StructuralPlausibilityRegistry.build(List.of(new RulePlugin())));
    }

    /** Remove the graph snapshot, leaving the manifest and Lucene index intact. */
    private static void deleteSnapshot(Path projectRoot) {
        try {
            java.nio.file.Files.deleteIfExists(IndexingCoordinator.graphSnapshotPath(projectRoot));
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Counts that fire the rule: many methods, zero calls. */
    private static Map<String, Integer> implausibleKinds() {
        return Map.of("java.method", 47_312);
    }

    private static ImpactResult impactOnOrigin(RetrievalService service) {
        return service.impact(new ImpactQuery(ORIGIN, RetrievalControls.defaults(), null));
    }

    private static List<String> codes(ImpactResult result) {
        return result.diagnostics().stream().map(Diagnostic::code).toList();
    }

    @Test
    void impactDropsTheHonestZeroOnAnImplausibleGeneration(@TempDir Path project) {
        RetrievalService service =
                serviceWith(project, implausibleKinds(), Map.of("declares", 119_176));

        ImpactResult result = impactOnOrigin(service);

        assertThat(result.impacted()).isEmpty();
        // "Origin has no recorded dependents" is a false statement on a wiped call graph.
        assertThat(codes(result)).doesNotContain("impact.no_dependents").contains(IMPLAUSIBLE);
    }

    @Test
    void impactKeepsTheHonestZeroOnAHealthyGeneration(@TempDir Path project) {
        // SC-004 second half. A suppression that fires unconditionally would pass the cell above and
        // silently remove a feature (200's honest zero) that is correct and useful.
        RetrievalService service = serviceWith(project, implausibleKinds(), Map.of("calls", 5000));

        ImpactResult result = impactOnOrigin(service);

        assertThat(result.impacted()).isEmpty();
        assertThat(codes(result)).contains("impact.no_dependents").doesNotContain(IMPLAUSIBLE);
    }

    @Test
    void driftAloneKeepsTheHonestZero(@TempDir Path project) {
        // T018 — THE DISCRIMINATOR, and a characterization pin rather than a RED-first cell: this
        // behaviour is already correct today and must STAY correct. It is the only cell that fails if
        // the suppression is keyed on freshness == "PARTIAL" instead of on the verdict, because drift
        // also produces PARTIAL while implying nothing whatever about graph shape.
        RetrievalService service = serviceWith(project, implausibleKinds(), Map.of("calls", 5000));
        service.recordDriftForTest("snapshot-gen-other");

        assertThat(service.status().freshness()).isEqualTo("PARTIAL");

        ImpactResult result = impactOnOrigin(service);

        assertThat(codes(result)).contains("impact.no_dependents").doesNotContain(IMPLAUSIBLE);
    }

    @Test
    void traverseReadsThroughAndCarriesTheReason(@TempDir Path project) {
        // D7: the walk still happens (presence survives), and the empty path set is accompanied by the
        // reason it cannot be read as absence — NOT by retrieval.stale_generation alone.
        RetrievalService service =
                serviceWith(project, implausibleKinds(), Map.of("declares", 119_176));

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(ORIGIN, "java.class:fixture.Absent", 3, 5,
                        java.util.Set.of(), RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.diagnostics()).contains(IMPLAUSIBLE);
        assertThat(result.diagnostics()).doesNotContain("retrieval.stale_generation");
        // Read through, not short-circuited: the freshness is reported honestly rather than as FRESH.
        assertThat(result.freshness()).isEqualTo("PARTIAL");
    }

    @Test
    void presenceSurvivesImplausibilityOnlyAbsenceIsSuppressed(@TempDir Path project) {
        // T020 / data-model invariant 3. The over-correction this guards against is real and tempting:
        // "the generation is untrustworthy, so return nothing." That would make the feature suppress
        // TRUE POSITIVES in the name of honesty. A surviving edge is still evidence; only the claim
        // that nothing exists is unfounded.
        RetrievalService service =
                serviceWith(project, implausibleKinds(), Map.of("declares", 119_176), true);

        ImpactResult result = impactOnOrigin(service);

        assertThat(result.impacted()).isNotEmpty();
        assertThat(result.impacted()).extracting(io.effective.retrieval.core.api.model.ImpactHop::artifactId).contains(CALLER);
        // The finding is returned AND the caveat travels with it.
        assertThat(codes(result)).contains(IMPLAUSIBLE).doesNotContain("impact.no_dependents");
    }

    @Test
    void queryGraphReplacesNoResultsWithTheReason(@TempDir Path project) {
        RetrievalService service =
                serviceWith(project, implausibleKinds(), Map.of("declares", 119_176));

        RetrievalService.GraphQueryResult result = service.queryGraph(
                new RetrievalService.GraphQueryRequest(ORIGIN, java.util.Set.of(),
                        RetrievalService.Direction.OUTGOING, 3, Map.of(), null, 50, 10_000));

        assertThat(result.nodes()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("graph_query.no_results")
                .contains(IMPLAUSIBLE);
    }

    @Test
    void explainRelatedReplacesNoPathWithAnIndexClaim(@TempDir Path project) {
        // SC-008's second surface, which the diff gate correctly flagged as untested.
        // NO_PATH_WITHIN_BOUNDS asserts something about the GRAPH — "no path exists within these
        // bounds". On an implausible generation the edges may simply be gone, so that assertion is
        // unfounded and is replaced by one about the INDEX. A distinct code, not reworded prose, so an
        // agent filtering on codes can tell the two apart.
        // Both endpoints must EXIST, or rule 5 (missing_endpoint) fires before the empty-path rule and
        // the cell would silently test the wrong branch. The edge runs CALLER -> ORIGIN, so a FORWARD
        // query ORIGIN -> CALLER finds no path while both ids resolve.
        RetrievalService service =
                serviceWith(project, implausibleKinds(), Map.of("declares", 119_176), true);
        io.effective.retrieval.core.runtime.explain.ExplainRelatedFormatter formatter =
                new io.effective.retrieval.core.runtime.explain.ExplainRelatedFormatter(service, null);

        io.effective.retrieval.core.runtime.explain.ProofTrace trace = formatter.formatTargetMode(
                io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest.of(ORIGIN, CALLER));

        assertThat(trace.whyNot()).isNotNull();
        assertThat(trace.whyNot().reason())
                .isEqualTo(io.effective.retrieval.core.runtime.explain.WhyNot.ABSENCE_NOT_TRUSTWORTHY);
        assertThat(trace.whyNot().reason())
                .isNotEqualTo(io.effective.retrieval.core.runtime.explain.WhyNot.NO_PATH_WITHIN_BOUNDS);
    }

    @Test
    void explainRelatedKeepsNoPathOnAHealthyGeneration(@TempDir Path project) {
        // The control. A replacement that fires unconditionally would pass the cell above while
        // destroying the honest "no path within bounds" answer on every healthy project.
        RetrievalService service =
                serviceWith(project, implausibleKinds(), Map.of("calls", 5000), true);
        io.effective.retrieval.core.runtime.explain.ExplainRelatedFormatter formatter =
                new io.effective.retrieval.core.runtime.explain.ExplainRelatedFormatter(service, null);

        io.effective.retrieval.core.runtime.explain.ProofTrace trace = formatter.formatTargetMode(
                io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest.of(ORIGIN, CALLER));

        assertThat(trace.whyNot()).isNotNull();
        assertThat(trace.whyNot().reason())
                .isNotEqualTo(io.effective.retrieval.core.runtime.explain.WhyNot.ABSENCE_NOT_TRUSTWORTHY);
    }

    @Test
    void queryGraphCarriesTheCaveatOnNonEmptyResultsToo(@TempDir Path project) {
        // FR-003's "non-empty results MUST still carry the diagnostic", which the first implementation
        // missed: it only touched the verdict inside the no-results factory, so a NON-empty node set on
        // an implausible generation came back with no caveat at all. A partial answer that looks
        // complete is the failure this feature exists to prevent, and it is worse than an empty one
        // because it carries the authority of real data.
        RetrievalService service =
                serviceWith(project, implausibleKinds(), Map.of("declares", 119_176), true);

        RetrievalService.GraphQueryResult result = service.queryGraph(
                new RetrievalService.GraphQueryRequest(CALLER, java.util.Set.of(),
                        RetrievalService.Direction.OUTGOING, 3, Map.of(), null, 50, 10_000));

        assertThat(result.nodes()).isNotEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code).contains(IMPLAUSIBLE);
    }

    @Test
    void traverseDegradesRatherThanThrowingWhenTheSnapshotIsAlsoMissing(@TempDir Path project) {
        // The final review's Important 2, both halves.
        //
        // (i) An implausible generation that ALSO lost its snapshot must not throw. Reading through
        // reaches loadGraphSnapshot(), which propagates by design (a seam rule pinned by
        // TraverseSnapshotLoadFailureGuardTest), and nothing above traverse() catches it — so the tool
        // would throw rather than degrade. impact and query_graph each carry their own catch.
        //
        // (ii) The degraded response must still say WHY the generation cannot support an absence claim.
        // A first attempt at this fix returned retrieval.stale_generation alone, which is exactly the
        // masking SC-009 exists to catch — it would have institutionalised the very defect the feature
        // was built to prevent.
        RetrievalService service =
                serviceWith(project, implausibleKinds(), Map.of("declares", 119_176));
        deleteSnapshot(project);

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(ORIGIN, CALLER, 3, 5,
                        java.util.Set.of(), RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).isEmpty();
        assertThat(result.diagnostics())
                .as("the degraded response must name the implausibility, not only the staleness")
                .contains("retrieval.stale_generation", IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM);
    }

    @Test
    void traverseStillReadsThroughWhenOnlyTheGENERATIONMismatches(@TempDir Path project) {
        // The other half of the same finding, and the reason the fix is a scoped catch rather than a
        // status-code pre-screen. status() emits retrieval.stale_generation for a mere generation
        // MISMATCH as well as for a missing snapshot. Screening on that code would short-circuit a
        // generation whose snapshot loads perfectly well, returning zero paths for EVERY query —
        // "actively wrong", in the plan's words, because it destroys presence-survives.
        RetrievalService service =
                serviceWith(project, implausibleKinds(), Map.of("declares", 119_176), true);
        // Snapshot present and loadable; make the manifest generation disagree with Lucene's.
        new IndexingManifestStore().save(IndexingCoordinator.manifestPath(project),
                new IndexingManifest("generation-MISMATCH", 47_312, implausibleKinds(), List.of(),
                        List.of(), List.of(), "2026-08-14T00:00:00Z", Map.of(), Map.of(), 119_176,
                        Map.of("declares", 119_176), List.of(), 0L));

        RetrievalService.TraverseResult result = service.traverse(
                new RetrievalService.TraverseQuery(CALLER, ORIGIN, 3, 5,
                        java.util.Set.of(), RetrievalService.TraverseDirection.FORWARD));

        // The walk happened: a real edge is still reachable despite the mismatch.
        assertThat(result.paths()).isNotEmpty();
        assertThat(result.diagnostics()).contains(IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM);
    }

    @Test
    void queryGraphKeepsNoResultsOnAHealthyGeneration(@TempDir Path project) {
        RetrievalService service = serviceWith(project, implausibleKinds(), Map.of("calls", 5000));

        RetrievalService.GraphQueryResult result = service.queryGraph(
                new RetrievalService.GraphQueryRequest(ORIGIN, java.util.Set.of(),
                        RetrievalService.Direction.OUTGOING, 3, Map.of(), null, 50, 10_000));

        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains("graph_query.no_results")
                .doesNotContain(IMPLAUSIBLE);
    }

    // ================================================================ feature 345 (T033, F1a)

    /**
     * Feature 345 (T033) — {@code impact} suppresses its honest zero on a COVERAGE violation too.
     *
     * <p>F1a: this site and {@code query_graph}'s below are reachable with the CODE-SET widen alone —
     * neither has a freshness short-circuit to admit past, so nothing else has to change for them.
     * That is why {@code traverse}'s admission fix is scoped to {@code traverse}.
     *
     * <p>The generation here is structurally HEALTHY — 5,000 {@code calls} edges, so 337's rule does not
     * fire. Only the coverage verdict demotes it, which is what makes this a test of the widened code
     * set rather than a second test of 337.
     */
    @Test
    void impactDropsTheHonestZeroOnACoverageViolation(@TempDir Path project) {
        RetrievalService service = serviceWithCoverageViolation(project, Map.of("calls", 5000));

        ImpactResult result = impactOnOrigin(service);

        assertThat(service.status().freshness()).isEqualTo("INVALID");
        assertThat(codes(result)).doesNotContain("impact.no_dependents")
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void queryGraphReplacesNoResultsWithTheCoverageViolation(@TempDir Path project) {
        RetrievalService service = serviceWithCoverageViolation(project, Map.of("calls", 5000));

        RetrievalService.GraphQueryResult result = service.queryGraph(
                new RetrievalService.GraphQueryRequest(ORIGIN, java.util.Set.of(),
                        RetrievalService.Direction.OUTGOING, 3, Map.of(), null, 50, 10_000));

        assertThat(result.nodes()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("graph_query.no_results")
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void theCensusMissingCodeNeverSuppressesAnHonestZero(@TempDir Path project) {
        // Plan note 4 / FR-033: index.census_missing demotes the aggregate and is deliberately NOT
        // registered with 337's suppression. Widening suppression on a corruption path would change a
        // surface set FR-033 forbids widening, and the INVALID aggregate plus UNKNOWN completeness
        // already carry the warning.
        RetrievalService service = serviceWithCensusMarkerButNoCensus(project, Map.of("calls", 5000));

        ImpactResult result = impactOnOrigin(service);

        assertThat(service.status().freshness()).isEqualTo("INVALID");
        assertThat(codes(result)).contains("impact.no_dependents");
    }

    /** A generation whose persisted census records a FAILED extractor with a matched type domain. */
    private static RetrievalService serviceWithCoverageViolation(Path projectRoot,
            Map<String, Integer> linkTypeCounts) {
        return withManifestComponents(projectRoot, linkTypeCounts,
                io.effective.retrieval.core.runtime.index.CoverageCensus.CENSUS_SCHEMA_VERSION,
                violationCensus());
    }

    /** The FR-037 shape: marker present, census absent. */
    private static RetrievalService serviceWithCensusMarkerButNoCensus(Path projectRoot,
            Map<String, Integer> linkTypeCounts) {
        return withManifestComponents(projectRoot, linkTypeCounts,
                io.effective.retrieval.core.runtime.index.CoverageCensus.CENSUS_SCHEMA_VERSION, null);
    }

    private static RetrievalService withManifestComponents(Path projectRoot,
            Map<String, Integer> linkTypeCounts, Integer marker,
            io.effective.retrieval.core.runtime.index.CoverageCensus census) {
        RetrievalService service = serviceWith(projectRoot, Map.of("java.class", 1), linkTypeCounts);
        IndexingManifestStore store = new IndexingManifestStore();
        IndexingManifest prior = store.load(IndexingCoordinator.manifestPath(projectRoot)).orElseThrow();
        store.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(prior.generationId(), prior.artifactCount(), prior.kindCounts(),
                        prior.pluginStatuses(), prior.diagnostics(), prior.diagnosticSummaries(),
                        prior.completedAt(), prior.rootOriginCounts(), prior.profileRoots(),
                        prior.linkCount(), prior.linkTypeCounts(), prior.activePlugins(),
                        prior.elapsedMillis(), prior.graphLinkCount(), prior.frameworkSelections(),
                        prior.engineIndexSchemaVersion(), prior.luceneMajorMinor(), prior.producerBuild(),
                        marker, census));
        return service;
    }

    private static io.effective.retrieval.core.runtime.index.CoverageCensus violationCensus() {
        return new io.effective.retrieval.core.runtime.index.CoverageCensus("generation-1",
                List.of(new io.effective.retrieval.core.runtime.index.CoverageCensus.ExtractorRow(
                        "suppression-fixture", 1, 0,
                        io.effective.retrieval.core.runtime.index.PluginRunStatus.FAILED,
                        io.effective.retrieval.core.runtime.index.CoverageCensus.DOMAIN_MATCHED_NONZERO)),
                0, 1, false, false, Map.of());
    }

    private static Artifact artifact(String id, String name) {
        Evidence evidence = new Evidence("suppression-fixture", "src/fixture/" + name + ".java", 1, 1, name,
                "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "fixture", name, "fixture." + name, "summary",
                "search", "src/fixture/" + name + ".java:L1-L9", Map.of(), "suppression-fixture",
                "generation-1", List.of(evidence));
    }

    private static Link callsLink(String sourceId, String targetId) {
        Evidence evidence = new Evidence("suppression-fixture", "src/fixture/Caller.java", 3, 3, "calls",
                "fixture", Confidence.EXACT);
        return new Link(sourceId + "|calls|" + targetId, sourceId, targetId, "calls", Confidence.EXACT,
                "fixture", Map.of(), "suppression-fixture", "generation-1", List.of(evidence));
    }

    private record RulePlugin() implements RetrievalPlugin {

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("suppression-stub", "1.0.0", List.of(), List.of(),
                    List.of("java.method"), List.of("calls"), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<StructuralPlausibilityRule> structuralPlausibilityRules() {
            return List.of(new StructuralPlausibilityRule("java.method", 1000, "calls"));
        }
    }
}
