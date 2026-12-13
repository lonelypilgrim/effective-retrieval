package io.effective.retrieval.core.api.output;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.DiffSummary;
import io.effective.retrieval.core.api.model.FileSeedCount;
import io.effective.retrieval.core.api.model.ImpactOrigin;
import io.effective.retrieval.core.api.model.ImpactOrigins;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.SeedRange;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.UnmappedRegion;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 531 (FR-007, FR-015, FR-017): the served {@code originCap} / {@code origins} / {@code diff} keys, their
 * payload order, and the keys a null or empty value omits.
 */
class ImpactOriginsProjectionTest {

    private static final SourceLocation RANGE = new SourceLocation("src/p/T.java", 3, 9,
            RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);

    @Test
    void aRefusalWithoutADiffServesTheCapAndAnEmptyOriginsListOnly() {
        Map<String, Object> fields = ImpactOriginsProjection.fields(
                new ImpactOrigins(ImpactOrigins.ORIGIN_CAP, List.of(), null));

        assertThat(fields).containsExactly(Map.entry("originCap", 50), Map.entry("origins", List.of()));
    }

    @Test
    void anUnresolvedOriginServesOnlyItsRequestedIdAndStatus() {
        ImpactOrigin missing = new ImpactOrigin("java.method:q.Gone#g()", ImpactOrigin.NOT_FOUND, null, null, null,
                null, null);

        assertThat(origins(missing)).containsExactly(Map.of("requestedId", "java.method:q.Gone#g()",
                "status", "NOT_FOUND"));
    }

    @Test
    void emptyReachedByAndSeededByListsAreOmittedLikeNulls() {
        ImpactOrigin origin = new ImpactOrigin("x:A", ImpactOrigin.RESOLVED, "x:A", null, List.of(), List.of(), null);

        assertThat(origins(origin).getFirst()).containsExactly(Map.entry("requestedId", "x:A"),
                Map.entry("status", "RESOLVED"), Map.entry("resolvedId", "x:A"));
    }

    @Test
    void aResolvedDiffOriginServesEveryKeyInPayloadOrder() {
        ImpactOrigin origin = new ImpactOrigin("db.table:ORDERS", ImpactOrigin.RESOLVED, "db.table:sales.orders",
                RANGE, List.of("x:A", "x:B"), List.of(new SeedRange("src/p/T.java", "BASE", 4, 6)), 9);

        Map<String, Object> entry = origins(origin).getFirst();

        assertThat(entry.keySet()).containsExactly("requestedId", "status", "resolvedId", "location", "reachedBy",
                "seededBy", "seededByTotal");
        assertThat(entry).containsEntry("requestedId", "db.table:ORDERS")
                .containsEntry("resolvedId", "db.table:sales.orders")
                .containsEntry("reachedBy", List.of("x:A", "x:B"))
                .containsEntry("seededByTotal", 9);
        assertThat(entry.get("location")).isEqualTo(Map.of("path", "src/p/T.java", "startLine", 3, "endLine", 9,
                "rangePrecision", "ARTIFACT_RANGE", "coordinateSource", "PRIMARY_EVIDENCE"));
    }

    @Test
    void aSeedRangeServesPathSideAndLinesInThatOrder() {
        ImpactOrigin origin = new ImpactOrigin("x:A", ImpactOrigin.RESOLVED, "x:A", null, null,
                List.of(new SeedRange("src/A.java", "HEAD", 2, 2), new SeedRange("src/A.java", "HEAD", 7, 9)), null);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ranges = (List<Map<String, Object>>) origins(origin).getFirst().get("seededBy");

        assertThat(ranges).hasSize(2);
        assertThat(ranges.get(0)).containsExactly(Map.entry("path", "src/A.java"), Map.entry("side", "HEAD"),
                Map.entry("startLine", 2), Map.entry("endLine", 2));
        assertThat(ranges.get(1)).containsExactly(Map.entry("path", "src/A.java"), Map.entry("side", "HEAD"),
                Map.entry("startLine", 7), Map.entry("endLine", 9));
        assertThat(origins(origin).getFirst()).doesNotContainKey("seededByTotal");
    }

    @Test
    void aFileOnlyLocationServesNoLineKeys() {
        SourceLocation fileOnly = new SourceLocation("db/schema.sql", null, null, RangePrecision.FILE_ONLY,
                CoordinateSource.PRIMARY_EVIDENCE);
        ImpactOrigin origin = new ImpactOrigin("x:T", ImpactOrigin.RESOLVED, "x:T", fileOnly, null, null, null);

        assertThat(origins(origin).getFirst().get("location")).isEqualTo(Map.of("path", "db/schema.sql",
                "rangePrecision", "FILE_ONLY", "coordinateSource", "PRIMARY_EVIDENCE"));
    }

    @Test
    void originEntriesKeepTheRequestOrder() {
        ImpactOrigins origins = new ImpactOrigins(50, List.of(
                new ImpactOrigin("x:Z", ImpactOrigin.NOT_FOUND, null, null, null, null, null),
                new ImpactOrigin("x:A", ImpactOrigin.AMBIGUOUS, null, null, null, null, null)), null);

        assertThat(origins(origins)).extracting(e -> e.get("requestedId")).containsExactly("x:Z", "x:A");
        assertThat(origins(origins)).extracting(e -> e.get("status")).containsExactly("NOT_FOUND", "AMBIGUOUS");
    }

    @Test
    void aFullDiffBlockServesEveryKeyInPayloadOrder() {
        DiffSummary diff = new DiffSummary("b1", "h1", 4, 2, 2, 1, List.of("notes.txt"), 3,
                List.of(new UnmappedRegion("img.png", null, null, null, "BINARY", null)), 7,
                Map.of("BINARY", 1, "NO_ARTIFACT_SPAN", 6), List.of(new FileSeedCount("src/A.java", 2),
                        new FileSeedCount("src/B.java", 1)));

        Map<String, Object> block = diff(diff);

        assertThat(block.keySet()).containsExactly("baseCommit", "headCommit", "changedFiles", "mappedFiles",
                "unmappedFiles", "untrackedFiles", "untrackedPaths", "seedCount", "unmapped", "unmappedTotal",
                "unmappedByReason", "topFiles");
        assertThat(block).containsEntry("baseCommit", "b1").containsEntry("headCommit", "h1")
                .containsEntry("changedFiles", 4).containsEntry("mappedFiles", 2).containsEntry("unmappedFiles", 2)
                .containsEntry("untrackedFiles", 1).containsEntry("untrackedPaths", List.of("notes.txt"))
                .containsEntry("seedCount", 3).containsEntry("unmappedTotal", 7);
        assertThat(block.get("topFiles")).isEqualTo(List.of(Map.of("path", "src/A.java", "seeds", 2),
                Map.of("path", "src/B.java", "seeds", 1)));
    }

    @Test
    void anEmptyDiffKeepsItsZeroCountsButOmitsUntrackedPathsAndTopFiles() {
        DiffSummary diff = new DiffSummary("b1", "WORKTREE", 0, 0, 0, 0, List.of(), 0, List.of(), 0, Map.of(),
                List.of());

        Map<String, Object> block = diff(diff);

        assertThat(block).containsExactly(Map.entry("baseCommit", "b1"), Map.entry("headCommit", "WORKTREE"),
                Map.entry("changedFiles", 0), Map.entry("mappedFiles", 0), Map.entry("unmappedFiles", 0),
                Map.entry("untrackedFiles", 0), Map.entry("seedCount", 0), Map.entry("unmapped", List.of()),
                Map.entry("unmappedTotal", 0), Map.entry("unmappedByReason", Map.of()));
    }

    @Test
    void theDiffBlockFollowsTheOriginsList() {
        DiffSummary diff = new DiffSummary("b1", "h1", 0, 0, 0, 0, List.of(), 0, List.of(), 0, Map.of(), null);

        Map<String, Object> fields = ImpactOriginsProjection.fields(new ImpactOrigins(50, List.of(), diff));

        assertThat(fields.keySet()).containsExactly("originCap", "origins", "diff");
    }

    @Test
    void aWholeFileRegionServesPathAndReasonOnly() {
        assertThat(unmapped(new UnmappedRegion("lib", null, null, null, "SUBMODULE", null)))
                .containsExactly(Map.entry("path", "lib"), Map.entry("reason", "SUBMODULE"));
    }

    @Test
    void aTypeBodyPointServesItsSideLinesReasonAndTypeIdInOrder() {
        assertThat(unmapped(new UnmappedRegion("src/T.java", "HEAD", 9, 9, "POINT_IN_TYPE_BODY", "java.class:p.T")))
                .containsExactly(Map.entry("path", "src/T.java"), Map.entry("side", "HEAD"),
                        Map.entry("startLine", 9), Map.entry("endLine", 9), Map.entry("reason", "POINT_IN_TYPE_BODY"),
                        Map.entry("typeId", "java.class:p.T"));
    }

    @Test
    void theReasonHistogramIsServedInAscendingReasonOrder() {
        DiffSummary diff = new DiffSummary("b1", "h1", 3, 0, 3, 0, List.of(), 0, List.of(), 3,
                Map.of("TOO_LARGE", 1, "BINARY", 1, "NOT_INDEXED", 1), null);

        @SuppressWarnings("unchecked")
        Map<String, Integer> byReason = (Map<String, Integer>) diff(diff).get("unmappedByReason");

        assertThat(byReason.keySet()).containsExactly("BINARY", "NOT_INDEXED", "TOO_LARGE");
    }

    private static List<Map<String, Object>> origins(ImpactOrigin origin) {
        return origins(new ImpactOrigins(50, List.of(origin), null));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> origins(ImpactOrigins origins) {
        return (List<Map<String, Object>>) ImpactOriginsProjection.fields(origins).get("origins");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> diff(DiffSummary diff) {
        return (Map<String, Object>) ImpactOriginsProjection.fields(new ImpactOrigins(50, List.of(), diff))
                .get("diff");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> unmapped(UnmappedRegion region) {
        DiffSummary diff = new DiffSummary("b1", "h1", 1, 0, 1, 0, List.of(), 0, List.of(region), 1,
                Map.of(region.reason(), 1), null);
        return ((List<Map<String, Object>>) diff(diff).get("unmapped")).getFirst();
    }
}
