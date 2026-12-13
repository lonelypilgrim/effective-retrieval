package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * Feature 345 (FR-001..FR-005, FR-008, FR-013, FR-016) — the BOUNDED, routine-poll projection of a
 * generation's coverage census. The full census stays behind the verbose/detail request; this is what
 * every index-state payload carries.
 *
 * <p>It is present for EVERY bound generation — {@code FRESH} included, {@code SUCCEEDED} or not,
 * coverage verdict or not. {@link #honestZero} is the reason: MCP drops INFO diagnostics
 * unconditionally, so {@code index.honest_zero} is invisible on that wire and this boolean is the only
 * honest-zero carrier there. Gating the summary on a verdict would delete it, because an honest zero
 * by definition carries no verdict.
 *
 * <p>Written as an explicit {@code null} key when no generation is bound. An OMITTED key reads as
 * "fine", which is the inference SC-009 forbids.
 *
 * @param walkedFileCount distinct files the run's project-root walk accepted (after profile and secret
 *                        exclusion). Equals {@code completenessDenominator + unclaimedByAnyExtractorCount}
 *                        — every accepted path is claimed by at least one active type domain or by none
 * @param completenessNumerator UNTRUNCATED; never re-derived by summing the bounded lists below
 * @param completenessDenominator UNTRUNCATED; never re-derived by summing the bounded lists below
 * @param excludedByRuleCount secret-skip plus profile-selector rejects, tallied ON the walk — such a
 *                            path never enters the walk's result, so it cannot be derived from it
 * @param unclaimedByAnyExtractorCount walked and accepted, claimed by no active extractor's type domain
 * @param honestZero zero artifacts AND a zero denominator: a valid, empty index, not a demotion
 * @param partialWalk the inventory walk hit an {@code IOException} and is incomplete
 * @param extensionCounts per-extension walked-file counts, at most {@link #MAX_ITEMS} entries
 * @param extensionOther the dropped remainder for {@code extensionCounts}, or {@code null} when the
 *                       list was not truncated
 * @param extractorRows per-extractor rows, at most {@link #MAX_ITEMS} entries
 * @param extractorOther the dropped remainder for {@code extractorRows}, or {@code null} when the list
 *                       was not truncated
 * @param domainUnknownExtractors plugin IDS ONLY of extractors whose type domain is undeterminable. No
 *                                file count: an undeterminable domain did not match zero files, it
 *                                cannot be asked. An id is on this roster iff its row's
 *                                {@code domainState} is {@link ExtractorRow#DOMAIN_UNKNOWN}
 * @param extensionTruncation truncation metadata for {@code extensionCounts}
 * @param extractorTruncation truncation metadata for {@code extractorRows}
 * @since 345
 */
public record CensusSummary(
        int walkedFileCount,
        int completenessNumerator,
        int completenessDenominator,
        int excludedByRuleCount,
        int unclaimedByAnyExtractorCount,
        boolean honestZero,
        boolean partialWalk,
        List<ExtensionCount> extensionCounts,
        Remainder extensionOther,
        List<ExtractorRow> extractorRows,
        Remainder extractorOther,
        List<String> domainUnknownExtractors,
        IndexingValidationSummary.Truncation extensionTruncation,
        IndexingValidationSummary.Truncation extractorTruncation
) {

    /**
     * The bound on each breakdown list.
     *
     * <p>The number is TAKEN from {@code ManifestValidationSummaryMapper.MAX_ITEMS}
     * ({@code retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/index/ManifestValidationSummaryMapper.java:31}),
     * not invented. It is duplicated here rather than widening that private constant's visibility for a
     * single caller — the same call feature 337 recorded in the hot-class inventory when it declined to
     * widen an API surface for one reader. Keep the two in step by hand if either ever moves.
     */
    public static final int MAX_ITEMS = 100;

    public CensusSummary {
        if (walkedFileCount < 0 || completenessNumerator < 0 || completenessDenominator < 0
                || excludedByRuleCount < 0 || unclaimedByAnyExtractorCount < 0) {
            throw new IllegalArgumentException("census summary counts must be >= 0");
        }
        if (completenessNumerator > completenessDenominator) {
            throw new IllegalArgumentException("census summary numerator must be <= denominator");
        }
        if (honestZero && completenessDenominator != 0) {
            throw new IllegalArgumentException(
                    "honestZero requires a zero denominator (no walked file matched any type domain)");
        }
        extensionCounts = List.copyOf(extensionCounts == null ? List.of() : extensionCounts);
        extractorRows = List.copyOf(extractorRows == null ? List.of() : extractorRows);
        domainUnknownExtractors =
                List.copyOf(domainUnknownExtractors == null ? List.of() : domainUnknownExtractors);
        if (extensionCounts.size() > MAX_ITEMS || extractorRows.size() > MAX_ITEMS) {
            throw new IllegalArgumentException("census summary lists are bounded at " + MAX_ITEMS);
        }
    }

    /** One per-extension row of the walked inventory (FR-001). */
    public record ExtensionCount(String extension, int walkedFileCount) {
        public ExtensionCount {
            if (extension == null || extension.isBlank()) {
                throw new IllegalArgumentException("extension is required");
            }
            if (walkedFileCount < 0) {
                throw new IllegalArgumentException("walkedFileCount must be >= 0");
            }
        }
    }

    /**
     * One per-extractor row (FR-002, FR-013).
     *
     * @param matchedFileCount ABSENT ({@code null}), never {@code 0}, when {@link #domainState} is
     *                         {@link #DOMAIN_UNKNOWN}. A {@code 0} there would read as "matched
     *                         nothing" (FR-012) rather than "cannot be asked" (FR-013), collapsing two
     *                         distinct requirements into one
     * @param runStatus the extractor's own persisted run status, verbatim, so a row never implies a
     *                  failure that was not recorded
     */
    public record ExtractorRow(
            String pluginId,
            Integer matchedFileCount,
            int artifactCount,
            String runStatus,
            String domainState
    ) {
        /** The extractor's type domain matched at least one walked file. */
        public static final String DOMAIN_MATCHED_NONZERO = "matched-nonzero";

        /** The type domain resolved and matched no walked file (FR-012 — never a violation). */
        public static final String DOMAIN_MATCHED_ZERO = "matched-zero";

        /** The extractor declares no usable file patterns, so its domain cannot be asked (FR-013). */
        public static final String DOMAIN_UNKNOWN = "domain-unknown";

        public ExtractorRow {
            if (pluginId == null || pluginId.isBlank()) {
                throw new IllegalArgumentException("pluginId is required");
            }
            if (artifactCount < 0) {
                throw new IllegalArgumentException("artifactCount must be >= 0");
            }
            if (!DOMAIN_MATCHED_NONZERO.equals(domainState) && !DOMAIN_MATCHED_ZERO.equals(domainState)
                    && !DOMAIN_UNKNOWN.equals(domainState)) {
                throw new IllegalArgumentException("unknown domainState: " + domainState);
            }
            if (DOMAIN_UNKNOWN.equals(domainState) && matchedFileCount != null) {
                throw new IllegalArgumentException(
                        "an undeterminable type domain has NO matched file count, not zero");
            }
            if (!DOMAIN_UNKNOWN.equals(domainState) && matchedFileCount == null) {
                throw new IllegalArgumentException("a resolved type domain must publish its match count");
            }
        }
    }

    /**
     * The explicit {@code other} remainder of a truncated list, so the bounded list plus this still
     * sums to the untruncated total (FR-004).
     *
     * @param entriesOmitted distinct entries dropped
     * @param walkedFileCountOmitted walked files those dropped entries accounted for. ABSENT
     *                               ({@code null}), never {@code 0}, for a list that is not a partition
     *                               of the walk: the per-extractor rows overlap (one file can be
     *                               claimed by several extractors), so there is no walked-file total
     *                               for them to sum to and a {@code 0} here would assert that the
     *                               dropped rows accounted for no files
     */
    public record Remainder(int entriesOmitted, Integer walkedFileCountOmitted) {
        public Remainder {
            if (entriesOmitted < 0) {
                throw new IllegalArgumentException("remainder counts must be >= 0");
            }
            if (walkedFileCountOmitted != null && walkedFileCountOmitted < 0) {
                throw new IllegalArgumentException("remainder counts must be >= 0");
            }
        }
    }
}
