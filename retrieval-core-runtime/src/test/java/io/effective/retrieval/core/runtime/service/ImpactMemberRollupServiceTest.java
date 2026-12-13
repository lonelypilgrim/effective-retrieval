package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.StructuralPlausibilityRule;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.StructuralPlausibilityRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 411 (ROADMAP #329) through the real {@code RetrievalService.impact}: a type origin rolls up
 * its declared members (US1), an empty roll-up says what it covered (US2), and an origin that declares
 * nothing answers exactly as before (FR-012).
 */
class ImpactMemberRollupServiceTest {
    private static final String T = "java.class:p.T";
    private static final String A = "java.method:p.T#a()";
    private static final String B = "java.method:p.T#b()";
    private static final String CTOR = "java.constructor:p.T#<init>()";
    private static final String S = "java.class:p.S";
    private static final String C1 = "java.method:p.C1#use()";
    private static final String C2 = "java.method:p.C2#make()";

    @TempDir
    Path projectRoot;

    @Test
    void aTypeAnswersWithItsMemberCallersEachNamingItsMember() {
        RetrievalService service = indexed(usOneArtifacts(), usOneLinks());

        ImpactResult result = service.impact(query(T, 1, 20));

        assertThat(result.impacted())
                .extracting(ImpactHop::artifactId, ImpactHop::artifactKind, ImpactHop::name, ImpactHop::hopDistance,
                        ImpactHop::linkType, ImpactHop::sourceLocation, ImpactHop::confidence, ImpactHop::viaMember)
                .containsExactly(
                        tuple(S, "java.class", "S", 1, "extends", "src/p/S.java:L1-L9", Confidence.EXACT, null),
                        tuple(C1, "java.method", "use", 1, "calls", "src/p/C1.java:L1-L9", Confidence.EXACT, A),
                        tuple(C2, "java.method", "make", 1, "calls", "src/p/C2.java:L1-L9", Confidence.EXACT, CTOR));
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("impact.member_rollup");
        Diagnostic rollup = result.diagnostics().getFirst();
        assertThat(rollup.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(rollup.message())
                .isEqualTo(T + " impact includes its 3 declared members (2 of them credited with a row).");
        assertThat(rollup.affectedArtifactIds()).containsExactly(T);
        assertThat(rollup.details()).isEqualTo(Map.of("members", 3, "contributingMembers", 2));
        assertThat(result.pageInfo().total()).isEqualTo(3);
    }

    @Test
    void aMethodOriginAnswersExactlyAsBeforeTheFeature() {
        RetrievalService service = indexed(usOneArtifacts(), usOneLinks());

        ImpactResult result = service.impact(query(A, 2, 20));

        // Pinned on the pre-feature build: a member's own impact keeps its type (via declares) and has
        // no member attribution and no roll-up diagnostic.
        assertThat(result.impacted())
                .extracting(ImpactHop::artifactId, ImpactHop::hopDistance, ImpactHop::linkType, ImpactHop::viaMember)
                .containsExactly(
                        tuple(T, 1, "declares", null),
                        tuple(C1, 1, "calls", null),
                        tuple(S, 2, "extends", null));
        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.pageInfo().total()).isEqualTo(3);
    }

    @Test
    void aTableOriginAnswersExactlyAsBeforeTheFeature() {
        String table = "db.table:orders";
        String reader = "java.method:p.Repo#load()";
        RetrievalService service = indexed(List.of(artifact(table, "db.table", "orders"),
                artifact(reader, "java.method", "load")), List.of(link(reader, table, "reads")));

        ImpactResult result = service.impact(query(table, 8, 20));

        assertThat(result.impacted())
                .extracting(ImpactHop::artifactId, ImpactHop::hopDistance, ImpactHop::linkType, ImpactHop::viaMember)
                .containsExactly(tuple(reader, 1, "reads", null));
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void pagingARolledUpAnswerVisitsEveryHopOnceInOrder() {
        List<Artifact> artifacts = new ArrayList<>(List.of(artifact(T, "java.class", "T"),
                artifact(A, "java.method", "a")));
        List<Link> links = new ArrayList<>(List.of(link(T, A, "declares")));
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            String caller = "java.method:q.C%02d#c()".formatted(i);
            artifacts.add(artifact(caller, "java.method", "c" + i));
            links.add(link(caller, A, "calls"));
            expected.add(caller);
        }
        RetrievalService service = indexed(artifacts, links);

        List<String> seen = new ArrayList<>();
        String cursor = null;
        List<Integer> pageSizes = new ArrayList<>();
        do {
            ImpactResult page = service.impact(new ImpactQuery(T, controls(1, 10), cursor));
            page.impacted().forEach(hop -> {
                assertThat(hop.viaMember()).isEqualTo(A);
                seen.add(hop.artifactId());
            });
            pageSizes.add(page.impacted().size());
            cursor = page.pageInfo().hasMore() ? page.pageInfo().cursor() : null;
        } while (cursor != null);

        assertThat(seen).containsExactlyElementsOf(expected);
        assertThat(pageSizes).containsExactly(10, 10, 5);
    }

    @Test
    void aTypeWhoseMembersHaveNoDependentsSaysWhatItCovered() {
        RetrievalService service = indexed(List.of(artifact(T, "java.class", "T"), artifact(A, "java.method", "a"),
                artifact(B, "java.method", "b")), List.of(link(T, A, "declares"), link(T, B, "declares"),
                link(A, B, "calls")));

        ImpactResult result = service.impact(query(T, 8, 20));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.member_rollup", "impact.no_dependents");
        assertThat(result.diagnostics().getFirst().message())
                .isEqualTo(T + " impact includes its 2 declared members (0 of them credited with a row).");
        Diagnostic zero = result.diagnostics().get(1);
        assertThat(zero.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(zero.message()).isEqualTo(T + " and its 2 declared members have no recorded dependents."
                + " A reference to the type that no link records (unresolved, ambiguous, external, or an index"
                + " built with type-reference links off) is not counted.");
        assertThat(zero.recommendedAction())
                .isEqualTo("Use search_source to find references to the type that no link records.");
        assertThat(zero.affectedArtifactIds()).containsExactly(T);
        assertThat(result.pageInfo().total()).isZero();
    }

    @Test
    void oneMemberDependentIsEnoughToDropTheHonestZero() {
        RetrievalService service = indexed(List.of(artifact(T, "java.class", "T"), artifact(A, "java.method", "a"),
                artifact(B, "java.method", "b"), artifact(C1, "java.method", "use")),
                List.of(link(T, A, "declares"), link(T, B, "declares"), link(C1, B, "calls")));

        ImpactResult result = service.impact(query(T, 8, 20));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId, ImpactHop::viaMember)
                .containsExactly(tuple(C1, B));
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("impact.member_rollup");
        assertThat(result.diagnostics().getFirst().details())
                .isEqualTo(Map.of("members", 2, "contributingMembers", 1));
    }

    @Test
    void aRollUpCutByTheBudgetReportsTheCutAndNeverAnHonestZero() {
        RetrievalService service = indexed(List.of(artifact(T, "java.class", "T"), artifact(A, "java.method", "a"),
                artifact(C1, "java.method", "use")), List.of(link(T, A, "declares"), link(C1, A, "calls")))
                .withTraceNodeBudget(2);

        ImpactResult result = service.impact(query(T, 8, 20));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("impact.member_rollup", "impact.search_budget_exhausted");
    }

    @Test
    void anImplausibleGenerationSuppressesTheRolledUpHonestZero() {
        List<Artifact> artifacts = List.of(artifact(T, "java.class", "T"), artifact(A, "java.method", "a"));
        RetrievalService service = indexed(artifacts, List.of(link(T, A, "declares")),
                Map.of("java.method", 47_312), Map.of("declares", 119_176))
                .withStructuralPlausibilityRegistry(StructuralPlausibilityRegistry.build(List.of(new RulePlugin())));

        ImpactResult result = service.impact(query(T, 8, 20));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains("impact.member_rollup", IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM)
                .doesNotContain("impact.no_dependents");
    }

    @Test
    void aTypeThatDeclaresNothingKeepsTodaysHonestZero() {
        RetrievalService service = indexed(List.of(artifact(T, "java.class", "T")), List.of());

        ImpactResult result = service.impact(query(T, 8, 20));

        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("impact.no_dependents");
        assertThat(result.diagnostics().getFirst().message()).isEqualTo(T + " has no recorded dependents.");
        assertThat(result.diagnostics().getFirst().recommendedAction())
                .isEqualTo("Use the indexed retrieval path or rebuild the index.");
    }

    @Test
    void aDeclaresTargetMissingFromTheSnapshotIsNotAMember() {
        // A dangling declares target (the link's target artifact is absent) does not make T a roll-up.
        RetrievalService service = indexed(List.of(artifact(T, "java.class", "T")),
                List.of(link(T, A, "declares")));

        ImpactResult result = service.impact(query(T, 8, 20));

        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("impact.no_dependents");
        assertThat(result.diagnostics().getFirst().message()).isEqualTo(T + " has no recorded dependents.");
    }

    @Test
    void theRollupCountCreditsOnlyMembersThatKeepARow() {
        // Diff gate (Codex): a dependent of two members is credited once, to the smaller member id, so the
        // count is of members credited with a row, not of members that have dependents.
        String both = "java.method:q.Both#c()";
        RetrievalService service = indexed(List.of(artifact(T, "java.class", "T"), artifact(A, "java.method", "a"),
                artifact(B, "java.method", "b"), artifact(both, "java.method", "c")),
                List.of(link(T, A, "declares"), link(T, B, "declares"), link(both, A, "calls"), link(both, B, "calls")));

        ImpactResult result = service.impact(query(T, 1, 20));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId, ImpactHop::viaMember)
                .containsExactly(tuple(both, A));
        Diagnostic rollup = result.diagnostics().getFirst();
        assertThat(rollup.message()).isEqualTo(T + " impact includes its 2 declared members (1 of them credited with a row).");
        assertThat(rollup.details()).containsExactlyInAnyOrderEntriesOf(Map.of("members", 2, "contributingMembers", 1));
    }

    @Test
    void aMemberWhoseDependentTiesWithTheOriginIsNotCredited() {
        // X extends T (through the origin, distance 1) and calls a (through a member, distance 1): the origin
        // wins the tie, so the row has no attribution and no member is credited.
        String x = "java.class:q.X";
        RetrievalService service = indexed(List.of(artifact(T, "java.class", "T"), artifact(A, "java.method", "a"),
                artifact(x, "java.class", "X")),
                List.of(link(T, A, "declares"), link(x, T, "extends"), link(x, A, "calls")));

        ImpactResult result = service.impact(query(T, 1, 20));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId, ImpactHop::linkType, ImpactHop::viaMember)
                .containsExactly(tuple(x, "extends", null));
        Diagnostic rollup = result.diagnostics().getFirst();
        assertThat(rollup.message()).isEqualTo(T + " impact includes its 1 declared member (0 of them credited with a row).");
        assertThat(rollup.details()).containsExactlyInAnyOrderEntriesOf(Map.of("members", 1, "contributingMembers", 0));
    }

    @Test
    void theAttributionCountsTowardTheResponseSizeBound() {
        RetrievalService service = indexed(usOneArtifacts(), usOneLinks());
        List<ImpactHop> all = service.impact(query(T, 1, 20)).impacted();
        // A bound that fits all three rows only if viaMember were free.
        int unattributed = ResponseEstimator.impactBytes(all.stream().map(h -> new ImpactHop(h.artifactId(),
                h.artifactKind(), h.name(), h.hopDistance(), h.linkType(), h.sourceLocation(), h.confidence()))
                .toList());
        RetrievalControls d = RetrievalControls.defaults();
        RetrievalControls bounded = new RetrievalControls(d.minScore(), 20, unattributed, d.maxHops(), 1,
                d.bm25MaxCandidates(), d.includeLowConfidence(), Set.of(), Set.of(), DetailLevel.STANDARD);

        ImpactResult page = service.impact(new ImpactQuery(T, bounded, null));

        assertThat(ResponseEstimator.impactBytes(all)).isGreaterThan(unattributed);
        assertThat(page.impacted()).extracting(ImpactHop::artifactId).containsExactly(S, C1);
        assertThat(page.pageInfo().byteEstimate()).isEqualTo(ResponseEstimator.impactBytes(page.impacted()));
        assertThat(page.pageInfo().hasMore()).isTrue();
    }

    private static List<Artifact> usOneArtifacts() {
        return List.of(artifact(T, "java.class", "T"), artifact(A, "java.method", "a"), artifact(B, "java.method", "b"),
                artifact(CTOR, "java.constructor", "T"), artifact(S, "java.class", "S"),
                artifact(C1, "java.method", "use"), artifact(C2, "java.method", "make"));
    }

    private static List<Link> usOneLinks() {
        return List.of(link(T, A, "declares"), link(T, B, "declares"), link(T, CTOR, "declares"),
                link(C1, A, "calls"), link(C2, CTOR, "calls"), link(S, T, "extends"), link(A, B, "calls"));
    }

    private static ImpactQuery query(String origin, int depth, int maxResults) {
        return new ImpactQuery(origin, controls(depth, maxResults), null);
    }

    private static RetrievalControls controls(int depth, int maxResults) {
        RetrievalControls d = RetrievalControls.defaults();
        return new RetrievalControls(d.minScore(), maxResults, d.maxResponseSize(), d.maxHops(), depth,
                d.bm25MaxCandidates(), d.includeLowConfidence(), Set.of(), Set.of(), DetailLevel.STANDARD);
    }

    private RetrievalService indexed(List<Artifact> artifacts, List<Link> links) {
        return indexed(artifacts, links, Map.of(), Map.of());
    }

    private RetrievalService indexed(List<Artifact> artifacts, List<Link> links, Map<String, Integer> kindCounts,
            Map<String, Integer> linkTypeCounts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        int artifactCount = kindCounts.isEmpty() ? artifacts.size()
                : kindCounts.values().stream().mapToInt(Integer::intValue).sum();
        int linkCount = linkTypeCounts.values().stream().mapToInt(Integer::intValue).sum();
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                artifactCount, kindCounts, List.of(), List.of(), List.of(), "2026-11-09T00:00:00Z", Map.of(), Map.of(),
                linkCount, linkTypeCounts, List.of(), 0L));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static Artifact artifact(String id, String kind, String name) {
        String file = "src/" + id.substring(id.indexOf(':') + 1).split("#")[0].replace('.', '/') + ".java";
        Evidence evidence = new Evidence("rollup-fixture", file, 1, 9, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "p", name, id.substring(id.indexOf(':') + 1), "summary " + name,
                "search " + name, file + ":L1-L9", Map.of(), "rollup-fixture", "generation-1", List.of(evidence));
    }

    private static Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("rollup-fixture", "src/link.java", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture", Map.of(), "rollup-fixture", "generation-1", List.of(evidence));
    }

    private record RulePlugin() implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("rollup-stub", "1.0.0", List.of(), List.of(), List.of("java.method"),
                    List.of("calls"), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<StructuralPlausibilityRule> structuralPlausibilityRules() {
            return List.of(new StructuralPlausibilityRule("java.method", 1000, "calls"));
        }
    }
}
