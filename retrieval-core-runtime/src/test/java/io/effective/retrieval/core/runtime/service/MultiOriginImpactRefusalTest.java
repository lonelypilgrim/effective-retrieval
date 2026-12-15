package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.A;
import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.B;
import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.C1;
import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.C2;
import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.D;
import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.L;
import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.T;
import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.Z;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiffSeedRequest;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactOrigin;
import io.effective.retrieval.core.api.model.ImpactOrigins;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.impact.diff.CountingLauncher;
import io.effective.retrieval.core.runtime.impact.multi.OriginCursor;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 531 (FR-001..FR-004, FR-016): request-level refusals of a multi-origin {@code impact} — which check runs
 * first, the exact diagnostic each one serves, the empty {@code origins} envelope — and how the origin-bound cursor
 * treats the same set given in another order, an unresolved extra id, and an unknown version.
 */
class MultiOriginImpactRefusalTest {

    private static final String GONE = "java.method:q.Gone#g()";
    private static final String CONFLICT_MESSAGE = "Give exactly one origin mode: artifactId, artifactIds, or "
            + "seedsFromDiff (with baseRef, headRef and diffPaths only alongside seedsFromDiff).";

    @TempDir
    Path projectRoot;

    @Test
    void aBlankEntryAnywhereInTheListRefusesTheWholeRequest() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);

        for (List<String> ids : List.of(List.of(""), List.of(A, "   "), List.of("\t", B))) {
            ImpactResult result = service.impact(ids(ids, 200, null));

            assertThat(result.diagnostics()).singleElement().satisfies(d -> {
                assertThat(d.code()).isEqualTo("impact.invalid_artifact_id");
                assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
                assertThat(d.message()).isEqualTo("Every artifactIds entry must be a non-blank artifact ID.");
            });
            assertEmptyRefusal(result, GenerationFreshnessState.CURRENT);
        }
    }

    @Test
    void idsAreTrimmedBeforeDuplicatesCollapse() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);

        ImpactResult result = service.impact(ids(List.of(" " + B, A, B + " ", A), 200, null));

        assertThat(result.origins().entries()).extracting(ImpactOrigin::requestedId).containsExactly(A, B);
        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(T, C1, C2, Z, D);
    }

    @Test
    void theCapCountsDistinctIdsAndRefusesBeforeAnyIdIsResolved() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);
        List<String> ids = new ArrayList<>(IntStream.range(0, 50).mapToObj(i -> "java.method:q.Gone" + i + "#g()")
                .toList());
        ids.add(A);
        ids.addAll(List.copyOf(ids.subList(0, 9)));

        ImpactResult result = service.impact(ids(ids, 200, null));

        assertThat(ids).hasSize(60);
        assertThat(result.diagnostics()).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("impact.origin_cap_exceeded");
            assertThat(d.message()).isEqualTo("51 distinct origins exceed the cap of 50; nothing was analysed "
                    + "(the set is never truncated).");
            assertThat(d.recommendedAction()).isEqualTo("Split the list into requests of at most 50 ids.");
            assertThat(d.producer()).isEqualTo("core-runtime");
            assertThat(d.details()).isEqualTo(Map.of("requested", 51, "cap", 50));
        });
        assertEmptyRefusal(result, GenerationFreshnessState.CURRENT);
    }

    @Test
    void anUnknownIdIsABareNotFoundEntryAndOnlyResolvedOriginsJoinTheHonestZero() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);

        ImpactResult result = service.impact(ids(List.of(L, GONE), 200, null));

        assertThat(result.origins().entries()).hasSize(2);
        assertThat(result.origins().entries().get(0))
                .isEqualTo(new ImpactOrigin(GONE, ImpactOrigin.NOT_FOUND, null, null, null, null, null));
        assertThat(result.origins().entries().get(1).status()).isEqualTo(ImpactOrigin.RESOLVED);
        assertThat(result.origins().entries().get(1).resolvedId()).isEqualTo(L);
        assertThat(result.origins().diff()).isNull();
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("impact.artifact_not_found"))
                .singleElement().extracting(Diagnostic::message).isEqualTo("Artifact not found: " + GONE);
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("impact.no_dependents"))
                .singleElement().satisfies(d -> {
                    assertThat(d.message()).isEqualTo(L + " has no recorded dependents.");
                    assertThat(d.affectedArtifactIds()).containsExactly(L);
                    assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
                });
    }

    @Test
    void everyFurtherModeConflictShapeServesTheExactConflictDiagnostic() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);
        CountingLauncher launcher = CountingLauncher.system();
        service.withImpactProcessLauncher(launcher);
        DiffSeedRequest diff = new DiffSeedRequest("HEAD", null, List.of("src"));
        List<ImpactQuery> conflicts = List.of(
                new ImpactQuery(null, null, null, true, controls(200), null),
                new ImpactQuery(null, List.of(), null, true, controls(200), null),
                new ImpactQuery(null, null, diff, true, controls(200), null),
                new ImpactQuery(A, List.of(B), diff, false, controls(200), null));

        for (ImpactQuery query : conflicts) {
            ImpactResult result = service.impact(query);

            assertThat(result.diagnostics()).singleElement().satisfies(d -> {
                assertThat(d.code()).isEqualTo("impact.origin_mode_conflict");
                assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
                assertThat(d.message()).isEqualTo(CONFLICT_MESSAGE);
                assertThat(d.recommendedAction()).isEqualTo("Send one of artifactId, artifactIds or seedsFromDiff.");
                assertThat(d.generationId()).isEqualTo("generation-1");
                assertThat(d.producer()).isEqualTo("core-runtime");
            });
            assertEmptyRefusal(result, GenerationFreshnessState.CURRENT);
        }
        assertThat(launcher.calls()).isEmpty();
    }

    @Test
    void theModeCheckRunsBeforeTheIndexCheck(@TempDir Path emptyRoot) {
        RetrievalService service = unindexed(emptyRoot);

        ImpactResult result = service.impact(new ImpactQuery(A, List.of(B), null, false, controls(200), null));

        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("impact.origin_mode_conflict");
        assertThat(result.origins()).isEqualTo(new ImpactOrigins(ImpactOrigins.ORIGIN_CAP, List.of(), null));
    }

    @Test
    void anUnindexedProjectRefusesEveryOtherwiseValidModeBeforeValidatingIdsOrStartingGit(
            @TempDir Path emptyRoot) {
        CountingLauncher launcher = CountingLauncher.system();
        RetrievalService service = unindexed(emptyRoot).withImpactProcessLauncher(launcher);
        List<ImpactQuery> queries = List.of(ids(List.of(A, B), 200, null), ids(List.of(""), 200, null),
                new ImpactQuery(null, null, new DiffSeedRequest(null, null, null), false, controls(200), null));

        for (ImpactQuery query : queries) {
            ImpactResult result = service.impact(query);

            assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("impact.not_indexed");
            assertEmptyRefusal(result, GenerationFreshnessState.NOT_INDEXED);
        }
        assertThat(launcher.calls()).isEmpty();
    }

    @Test
    void theContinuationCursorBindsTheAscendingResolvedOriginSet() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);

        ImpactResult page = service.impact(ids(List.of(B, A), 2, null));

        assertThat(page.impacted()).extracting(ImpactHop::artifactId).containsExactly(T, C1);
        String decoded = new String(Base64.getDecoder().decode(page.continuation().cursor()), StandardCharsets.US_ASCII);
        assertThat(decoded).matches("o2[|][0-9a-f]{64}[|]2");
        assertThat(page.pageInfo().cursor()).isEqualTo(page.continuation().cursor());
    }

    @Test
    void theSameSetInAnotherOrderWithDuplicatesReplaysTheCursor() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);
        String cursor = service.impact(ids(List.of(A, B), 2, null)).continuation().cursor();

        ImpactResult replay = service.impact(ids(List.of(B, A, B), 2, cursor));

        assertThat(replay.impacted()).extracting(ImpactHop::artifactId).containsExactly(C2, Z);
        assertThat(replay.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("impact.cursor_origin_mismatch", "impact.invalid_cursor");
        assertThat(replay.continuation().offset()).isEqualTo(4);
    }

    @Test
    void anUnresolvedExtraIdLeavesTheFingerprintAndTheCursorValid() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);
        String cursor = service.impact(ids(List.of(A, B), 2, null)).continuation().cursor();

        ImpactResult replay = service.impact(ids(List.of(A, B, GONE), 2, cursor));

        assertThat(replay.impacted()).extracting(ImpactHop::artifactId).containsExactly(C2, Z);
        assertThat(replay.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("impact.cursor_origin_mismatch", "impact.invalid_cursor");
        assertThat(replay.continuation().cursor())
                .isEqualTo(service.impact(ids(List.of(A, B), 2, cursor)).continuation().cursor());
    }

    @Test
    void anUnknownCursorVersionIsInvalidAndServesPageOne() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);
        String fingerprint = "0".repeat(64);
        String unknown = Base64.getEncoder().encodeToString(("o3|" + fingerprint + "|2").getBytes(StandardCharsets.UTF_8));

        ImpactResult result = service.impact(ids(List.of(A, B), 2, unknown));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(T, C1);
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("impact.invalid_cursor"))
                .singleElement().extracting(Diagnostic::message)
                .isEqualTo("Impact cursor is invalid; returning the first page.");
        assertThat(result.diagnostics()).extracting(Diagnostic::code).doesNotContain("impact.cursor_origin_mismatch");
    }

    @Test
    void aCursorPastTheLastRowRestartsWithADiagnostic() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);
        var first = service.impact(ids(List.of(A, B), 2, null));
        var token = new String(Base64.getDecoder().decode(first.continuation().cursor()), StandardCharsets.US_ASCII);
        String past = OriginCursor.encode(token.split("[|]")[1], 40);

        ImpactResult result = service.impact(ids(List.of(A, B), 2, past));

        assertThat(result.impacted()).isEqualTo(first.impacted());
        assertThat(result.pageInfo()).isEqualTo(first.pageInfo());
        assertThat(result.continuation()).isEqualTo(first.continuation());
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains("impact.invalid_cursor").doesNotContain("impact.cursor_origin_mismatch");
    }

    private static void assertEmptyRefusal(ImpactResult result, GenerationFreshnessState freshness) {
        assertThat(result.impacted()).isEmpty();
        assertThat(result.freshnessState()).isEqualTo(freshness);
        assertThat(result.origins()).isEqualTo(new ImpactOrigins(ImpactOrigins.ORIGIN_CAP, List.of(), null));
        assertThat(result.continuation()).isNull();
        assertThat(result.pageInfo()).isNull();
        assertThat(result.originArtifactId()).isNull();
    }

    private static RetrievalService unindexed(Path root) {
        return new RetrievalService(null, new LuceneArtifactSearch(), new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), root);
    }

    private static ImpactQuery ids(List<String> ids, int maxResults, String cursor) {
        return new ImpactQuery(null, ids, null, false, controls(maxResults), cursor);
    }

    private static RetrievalControls controls(int maxResults) {
        return new RetrievalControls(0.25, maxResults, 65_536, 8, 8, 200, true, Set.of(), Set.of());
    }
}
