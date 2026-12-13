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

import io.effective.retrieval.core.api.model.DatabaseTableDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.DiffSeedRequest;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactOrigin;
import io.effective.retrieval.core.api.model.ImpactOrigins;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 531 (T006): multi-origin {@code impact} through {@code RetrievalService}. */
class ImpactReadModelOriginsTest {

    private static final RetrievalControls WIDE = new RetrievalControls(0.25, 200, 65_536, 8, 8, 200, true,
            Set.of(), Set.of());

    @TempDir
    Path projectRoot;

    @Test
    void twoOriginsMergeTheirFullListsAtTheNearestDistance() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);

        ImpactResult result = service.impact(ids(List.of(B, A)));

        assertThat(result.originArtifactId()).isNull();
        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(T, C1, C2, Z, D);
        assertThat(result.impacted()).extracting(ImpactHop::reachedFrom)
                .containsExactly(List.of(A, B), List.of(A), List.of(A, B), List.of(B), List.of(A));
        assertThat(result.origins().originCap()).isEqualTo(ImpactOrigins.ORIGIN_CAP);
        assertThat(result.origins().entries()).extracting(ImpactOrigin::requestedId).containsExactly(A, B);
        assertThat(result.origins().entries()).allSatisfy(entry -> {
            assertThat(entry.status()).isEqualTo(ImpactOrigin.RESOLVED);
            assertThat(entry.location()).isNotNull();
        });
        assertThat(result.diagnostics()).extracting(Diagnostic::code).doesNotContain("impact.no_dependents");
    }

    @Test
    void eachMergedRowIsTheSingleCallsRowForItsFirstNearestOrigin() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);
        List<ImpactHop> fromA = service.impact(new ImpactQuery(A, WIDE, null)).impacted();
        List<ImpactHop> fromB = service.impact(new ImpactQuery(B, WIDE, null)).impacted();

        List<ImpactHop> merged = service.impact(ids(List.of(A, B))).impacted();

        for (ImpactHop row : merged) {
            String first = row.reachedFrom().getFirst();
            ImpactHop single = (first.equals(A) ? fromA : fromB).stream()
                    .filter(h -> h.artifactId().equals(row.artifactId())).findFirst().orElseThrow();
            assertThat(row.withReachedFrom(null)).isEqualTo(single);
        }
    }

    @Test
    void aTypeOriginKeepsItsMemberRollUpInsideTheMerge() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);
        List<ImpactHop> single = service.impact(new ImpactQuery(T, WIDE, null)).impacted();

        ImpactResult result = service.impact(ids(List.of(T, L)));

        assertThat(result.impacted()).extracting(h -> h.withReachedFrom(null)).containsExactlyElementsOf(single);
        assertThat(result.impacted()).extracting(ImpactHop::viaMember).doesNotContainNull();
        assertThat(result.diagnostics()).extracting(Diagnostic::code).contains("impact.member_rollup");
    }

    @Test
    void anOriginReachedByAnotherIsNotARowAndNamesWhoReachedIt() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);

        ImpactResult result = service.impact(ids(List.of(A, C1)));

        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(T, C2, D);
        assertThat(result.impacted()).extracting(ImpactHop::hopDistance).containsExactly(1, 1, 1);
        assertThat(result.impacted().get(2).reachedFrom()).containsExactly(C1);
        assertThat(result.origins().entries()).filteredOn(e -> e.requestedId().equals(C1))
                .singleElement().extracting(ImpactOrigin::reachedBy).isEqualTo(List.of(A));
    }

    @Test
    void anAmbiguousTableReferenceDoesNotStopTheResolvedOrigin() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot,
                List.of(ImpactOriginsGraphFixture.table("SALES", "ORDERS"),
                        ImpactOriginsGraphFixture.table("ARCHIVE", "ORDERS")), List.of());

        ImpactResult result = service.impact(ids(List.of(A, "db.table:ORDERS")));

        assertThat(result.origins().entries()).extracting(ImpactOrigin::requestedId, ImpactOrigin::status)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("db.table:ORDERS", ImpactOrigin.AMBIGUOUS),
                        org.assertj.core.groups.Tuple.tuple(A, ImpactOrigin.RESOLVED));
        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(T, C1, C2, D);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains(DatabaseTableDiagnosticCodes.LEGACY_AMBIGUOUS);
    }

    @Test
    void aMissingOriginIsNotFoundAndTheOthersStillServe() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);

        ImpactResult result = service.impact(ids(List.of(B, "java.method:q.Gone#g()")));

        assertThat(result.origins().entries()).extracting(ImpactOrigin::status)
                .containsExactly(ImpactOrigin.RESOLVED, ImpactOrigin.NOT_FOUND);
        assertThat(result.origins().entries().get(1).resolvedId()).isNull();
        assertThat(result.impacted()).extracting(ImpactHop::artifactId).containsExactly(T, C2, Z);
        assertThat(result.diagnostics()).extracting(Diagnostic::code).contains("impact.artifact_not_found");
    }

    @Test
    void noResolvedOriginGivesNoRowsAndNoHonestZero() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);

        ImpactResult result = service.impact(ids(List.of("java.method:q.Gone#g()", "java.method:q.Lost#l()")));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code).doesNotContain("impact.no_dependents");
        assertThat(result.origins().entries()).extracting(ImpactOrigin::status)
                .containsOnly(ImpactOrigin.NOT_FOUND);
    }

    @Test
    void everyOriginWithoutDependentsIsAnHonestZero() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);

        ImpactResult result = service.impact(ids(List.of(L, D)));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("impact.no_dependents"))
                .singleElement().satisfies(d -> assertThat(d.affectedArtifactIds()).containsExactly(D, L));
    }

    @Test
    void freshnessIsReportedOnceForTheWholeRequest() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);

        ImpactResult result = service.impact(ids(List.of(A, B, L)));

        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.CURRENT);
        assertThat(result.diagnostics()).extracting(Diagnostic::code).doesNotHaveDuplicates();
    }

    @Test
    void aSummaryDetailLevelKeepsReachedFromAndTheOriginsBlock() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);
        RetrievalControls summary = WIDE.withDetailLevel(DetailLevel.SUMMARY);

        ImpactResult result = service.impact(new ImpactQuery(null, List.of(A, B), null, false, summary, null));

        assertThat(result.impacted()).allSatisfy(row -> assertThat(row.reachedFrom()).isNotEmpty());
        assertThat(result.origins().entries()).hasSize(2);
    }

    @Test
    void anEmptyIdListIsAWarnedNoOriginsReply() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);

        ImpactResult result = service.impact(ids(List.of()));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.origins().entries()).isEmpty();
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("impact.no_origins"))
                .singleElement().extracting(Diagnostic::severity).isEqualTo(DiagnosticSeverity.WARN);
    }

    @Test
    void duplicatesCollapseBeforeTheCap() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);
        List<String> ids = new ArrayList<>(fortyNineMissingIdsPlus(A));
        ids.addAll(List.of(A, A, ids.get(3)));

        ImpactResult result = service.impact(ids(ids));

        assertThat(result.origins().entries()).hasSize(50);
        assertThat(result.diagnostics()).extracting(Diagnostic::code).doesNotContain("impact.origin_cap_exceeded");
        assertThat(result.impacted()).isNotEmpty();
    }

    @Test
    void fiftyOneDistinctIdsAreRefusedWithNoRows() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);
        List<String> ids = new ArrayList<>(fortyNineMissingIdsPlus(A));
        ids.add(B);

        ImpactResult result = service.impact(ids(ids));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.origins().entries()).isEmpty();
        assertThat(result.origins().originCap()).isEqualTo(50);
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("impact.origin_cap_exceeded"))
                .singleElement().satisfies(d -> {
                    assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
                    assertThat(d.details()).containsEntry("requested", 51).containsEntry("cap", 50);
                });
    }

    @Test
    void everyOriginModeConflictIsRefusedWithAnEmptyOriginsEnvelope() {
        RetrievalService service = ImpactOriginsGraphFixture.indexed(projectRoot);
        DiffSeedRequest diff = new DiffSeedRequest(null, null, null);
        List<ImpactQuery> conflicts = List.of(
                new ImpactQuery(A, List.of(B), null, false, WIDE, null),
                new ImpactQuery(A, null, diff, false, WIDE, null),
                new ImpactQuery(null, List.of(A), diff, false, WIDE, null),
                new ImpactQuery(null, List.of(A), null, true, WIDE, null),
                new ImpactQuery(A, null, null, true, WIDE, null));

        for (ImpactQuery query : conflicts) {
            ImpactResult result = service.impact(query);
            assertThat(result.impacted()).isEmpty();
            assertThat(result.origins().entries()).isEmpty();
            assertThat(result.diagnostics()).extracting(Diagnostic::code)
                    .containsExactly("impact.origin_mode_conflict");
        }
    }

    private static ImpactQuery ids(List<String> ids) {
        return new ImpactQuery(null, ids, null, false, WIDE, null);
    }

    private static List<String> fortyNineMissingIdsPlus(String present) {
        List<String> ids = new ArrayList<>(IntStream.range(0, 49)
                .mapToObj(i -> "java.method:q.Gone" + i + "#g()").toList());
        ids.add(present);
        return ids;
    }
}
