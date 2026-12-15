package io.effective.retrieval.core.runtime.coverage;

import io.effective.retrieval.core.api.model.TestReferences;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import java.util.List;

/**
 * Feature 113 — the BOUNDED, deterministic test→production coverage value returned by the
 * {@code get_test_coverage} MCP tool and the {@code test-coverage} CLI command (both via the shared
 * {@link TestCoverageService}).
 *
 * <p>This is a pure READ model computed per call by {@link TestCoverageReadModel} from the active
 * {@code GraphSnapshot}. It writes NO persisted links/artifacts and re-runs NO call resolution: each entry is
 * derived ONLY from the persisted {@code calls} / {@code tests} edges + artifact kinds, so feature 089
 * (symbol-solver) raising {@code calls} recall improves coverage with no change here.
 *
 * <p><b>Bounded by construction</b> (constitution VI): {@link #entries()} is capped (see
 * {@link TestCoverageReadModel#MAX_COVERAGE_ENTRIES}) and carries {@link #truncated()}/{@link #omittedCount()}
 * + a stable {@link #followupHandle()} when truncated.
 *
 * <p><b>Confidence/evidence precedence</b>: call-evidence ALWAYS ranks before naming-only; a naming-only
 * signal for a target already covered by call evidence is DROPPED (never overrides — FR-005).
 */
public record TestCoverageView(
            String status,
        String subjectId,
        String subjectKind,
        String direction,
        List<CoverageEntry> entries,
        Notes notes,
        boolean truncated,
        int omittedCount,
        String followupHandle,
        PageInfo pageInfo,
        PackingEvidence packingEvidence,
        List<Diagnostic> diagnostics,
        CoverageSummary coverageSummary,
        @com.fasterxml.jackson.annotation.JsonIgnore TestReferences testReferences
) {
    public TestCoverageView(
            String status, String subjectId, String subjectKind, String direction, List<CoverageEntry> entries,
                Notes notes, boolean truncated, int omittedCount, String followupHandle, PageInfo pageInfo,
                PackingEvidence packingEvidence, List<Diagnostic> diagnostics, CoverageSummary coverageSummary) {
        this(
                status, subjectId, subjectKind, direction, entries, notes, truncated, omittedCount, followupHandle,
                pageInfo, packingEvidence, diagnostics, coverageSummary, null);
    }

    public TestCoverageView withTestReferences(TestReferences refs) {
        return new TestCoverageView(
                status, subjectId, subjectKind, direction, entries, notes, truncated, omittedCount, followupHandle,
                pageInfo, packingEvidence, diagnostics, coverageSummary, refs);
    }

    /** Feature 200: diagnostics is additive and NEVER null — defaults to an empty list. */
    public TestCoverageView {
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
    }

    /**
     * Feature 230 — back-compat 12-arg constructor (no {@code coverageSummary}). The additive summary
     * defaults to {@code null} (absent on empty / not-yet-attached) so existing positional construction is
     * unchanged.
     */
    public TestCoverageView(
            String status,
            String subjectId,
            String subjectKind,
            String direction,
            List<CoverageEntry> entries,
            Notes notes,
            boolean truncated,
            int omittedCount,
            String followupHandle,
            PageInfo pageInfo,
            PackingEvidence packingEvidence,
            List<Diagnostic> diagnostics
    ) {
        this(status, subjectId, subjectKind, direction, entries, notes, truncated, omittedCount,
                followupHandle, pageInfo, packingEvidence, diagnostics, null);
    }

    /**
     * Back-compatible 9-arg constructor — pageInfo (083) + packingEvidence (156) default to null;
     * diagnostics (200) defaults to empty.
     */
    public TestCoverageView(
            String status,
            String subjectId,
            String subjectKind,
            String direction,
            List<CoverageEntry> entries,
            Notes notes,
            boolean truncated,
            int omittedCount,
            String followupHandle
    ) {
        this(status, subjectId, subjectKind, direction, entries, notes, truncated, omittedCount,
                followupHandle, null, null, List.of());
    }

    /**
     * Feature 200: an 11-arg constructor used by the read-model honest-empty seams to attach
     * explanatory diagnostics while pageInfo (083) + packingEvidence (156) default to null.
     */
    public TestCoverageView(
            String status,
            String subjectId,
            String subjectKind,
            String direction,
            List<CoverageEntry> entries,
            Notes notes,
            boolean truncated,
            int omittedCount,
            String followupHandle,
            List<Diagnostic> diagnostics
    ) {
        this(status, subjectId, subjectKind, direction, entries, notes, truncated, omittedCount,
                followupHandle, null, null, diagnostics);
    }

    /** Feature 083: a copy of this view with the given {@link PageInfo} attached. */
    public TestCoverageView withPageInfo(PageInfo pageInfo) {
        return new TestCoverageView(status, subjectId, subjectKind, direction, entries, notes, truncated,
                omittedCount, followupHandle, pageInfo, packingEvidence, diagnostics, coverageSummary, testReferences);
    }

    /**
     * Feature 230 (I4 / FR-019) — a copy with the additive {@link CoverageSummary} attached LATE (after
     * {@code enforceResponseSize} + {@code withPageInfo}) so it reflects the FULL pre-cap set yet survives the
     * trim rebuilds. {@code null} leaves the summary absent (empty-coverage canonical-parity).
     */
    public TestCoverageView withCoverageSummary(CoverageSummary coverageSummary) {
        return new TestCoverageView(status, subjectId, subjectKind, direction, entries, notes, truncated,
                omittedCount, followupHandle, pageInfo, packingEvidence, diagnostics, coverageSummary, testReferences);
    }

    /**
     * Feature 156 (FR-006/FR-009, OBSERVABILITY-ONLY) — a copy with the degenerate-{@code scoreBasis}
     * {@link PackingEvidence} attached. Present ONLY on truncation; coverage's kept set + order are UNCHANGED
     * (multiplicity is structurally 1 — G2-C1), so this is pure observability, NOT a selection change.
     */
    public TestCoverageView withPackingEvidence(PackingEvidence packingEvidence) {
        return new TestCoverageView(status, subjectId, subjectKind, direction, entries, notes, truncated,
                omittedCount, followupHandle, pageInfo, packingEvidence, diagnostics, coverageSummary, testReferences);
    }

    /** Status when the subject resolves in a bound/indexed snapshot and coverage was computed. */
    public static final String STATUS_OK = "ok";

    /** Status when nothing is bound/indexed, the snapshot is empty/unreadable, or the subject is unknown. */
    public static final String STATUS_NOT_INDEXED = "test_coverage.not_indexed";

    /** Subject is a {@code test.junit.method}: the entries are the production members it COVERS. */
    public static final String DIRECTION_COVERS = "covers";

    /** Subject is a {@code java.method}/{@code java.class}: the entries are the tests that COVER it. */
    public static final String DIRECTION_COVERED_BY = "covered_by";

    /** Evidence label for an entry derived from a persisted {@code calls} edge. */
    public static final String EVIDENCE_CALL = "call-evidence";

    /** Evidence label for an entry derived from a persisted {@code tests} (naming) link. */
    public static final String EVIDENCE_NAMING = "naming-only";

    public boolean indexed() {
        return STATUS_OK.equals(status);
    }

    /**
     * One covered production member (direction {@code covers}) or one covering test (direction
     * {@code covered_by}), with explicit evidence + confidence.
     *
     * @param targetId          the covered/covering artifact id
     * @param targetKind         its kind ({@code java.method}/{@code java.class}/{@code test.junit.method})
     * @param targetName         its display name (may be empty)
     * @param evidence           {@link #EVIDENCE_CALL} or {@link #EVIDENCE_NAMING}
     * @param confidence         {@code EXACT}/{@code INFERRED}/{@code HEURISTIC} (naming-only is always HEURISTIC)
     * @param interfaceCoverage  {@code true} when a {@code call-evidence} target is an interface-declared
     *                           method (un-redirected interface call; 0-or-many implementors — FR-008)
     */
    public record CoverageEntry(
            String targetId,
            String targetKind,
            String targetName,
            String evidence,
            String confidence,
            boolean interfaceCoverage
    ) {
    }

    /**
     * Bounded honesty diagnostics for the subject.
     *
     * @param callEvidenceCount       number of {@code call-evidence} entries surfaced
     * @param namingOnlyCount         number of {@code naming-only} entries surfaced
     * @param interfaceAmbiguityCount call-evidence entries whose target is interface-declared (FR-008)
     * @param droppedRedundantNaming  naming-only candidates dropped because call-evidence already covers the
     *                                target (FR-005)
     */
    public record Notes(
            int callEvidenceCount,
            int namingOnlyCount,
            int interfaceAmbiguityCount,
            int droppedRedundantNaming
    ) {
    }

    /**
     * Feature 230 — the additive ORIENTATION aggregate computed over the FULL pre-truncation coverage set.
     * Present only on a non-empty result (absent on empty for canonical-parity, FR-001). Bounded by
     * construction: {@code byContainer}/{@code topEntries} are capped at top-10 with honest indicators.
     *
     * @param total                   exact full pre-truncation entry count (FR-002)
     * @param byContainer             top-10 enclosing classes, count-DESC then container-ASC (FR-003)
     * @param distinctContainerCount  total distinct containers over the full set (honest cap indicator, FR-004)
     * @param byContainerOmittedCount {@code distinctContainerCount - byContainer.size()} ({@code >= 0})
     * @param topEntries              top-10 entries by the existing ENTRY_ORDER ranking (FR-006)
     */
    public record CoverageSummary(
            int total,
            List<ContainerCount> byContainer,
            int distinctContainerCount,
            int byContainerOmittedCount,
            List<TopEntry> topEntries
    ) {
        public CoverageSummary {
            byContainer = byContainer == null ? List.of() : List.copyOf(byContainer);
            topEntries = topEntries == null ? List.of() : List.copyOf(topEntries);
        }
    }

    /** Feature 230 — one enclosing-class bucket of the coverage distribution. */
    public record ContainerCount(String container, int count) {
    }

    /** Feature 230 — one ranked top entry (identity + its evidence/confidence labels). */
    public record TopEntry(String targetId, String targetKind, String evidence, String confidence) {
    }
}
