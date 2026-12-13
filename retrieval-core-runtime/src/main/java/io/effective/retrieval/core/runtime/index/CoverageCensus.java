package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 345 (FR-001..FR-008, FR-013, FR-017, FR-034, FR-037) — the per-generation record of what the
 * index run SAW versus what it produced.
 *
 * <p>Bound to exactly one {@code generationId} and persisted as an additive component of
 * {@link IndexingManifest}, so serve time reads it back with NO filesystem access. That is the whole
 * point of FR-017: a verdict recomputed from a live walk would answer differently after any edit, and
 * two polls of one generation must agree.
 *
 * <p>It is a PROJECTION over the walk the run already performs, never a second traversal.
 *
 * <h2>Invariants</h2>
 *
 * <ul>
 *   <li>{@code completenessNumerator <= completenessDenominator}. The numerator is INTERSECTED with the
 *       denominator set, and the intersection is load-bearing rather than incidental: an artifact's
 *       source path can name a library-resolved logical file the walk never saw.</li>
 *   <li>Every accepted walked path is claimed by at least one active type domain (the denominator) or
 *       by none ({@code unclaimedByAnyExtractorCount}); an excluded-by-rule path is in neither, because
 *       it never entered the walk's result at all.</li>
 *   <li>{@code honestZero} implies a zero denominator. (The other half of FR-016 — zero artifacts — is
 *       the manifest's to know, not the census's.)</li>
 *   <li>Truncating a breakdown list MUST NOT change the two scalars.</li>
 * </ul>
 *
 * @param generationId the generation this census describes; a census whose id does not equal its
 *                     manifest's is STRUCTURALLY INVALID and fails closed under FR-037
 * @param extensionCounts per-extension walked-file counts, bounded at {@link #MAX_ITEMS}
 * @param extractorRows per-extractor rows, bounded at {@link #MAX_ITEMS}
 * @param domainUnknownExtractors plugin IDS ONLY (FR-005) of extractors with an undeterminable domain
 * @param excludedByRuleCount secret-skip plus profile-selector rejects, tallied ON the walk
 * @param unclaimedByAnyExtractorCount walked, accepted, claimed by no active type domain
 * @param artifactPathsOutsideWalkCount synthesized / library-resolved artifact paths the walk never
 *                                      saw; excluded from the numerator by the R4 intersection, and
 *                                      counted here so the exclusion is visible rather than silent
 * @param completenessNumerator UNTRUNCATED
 * @param completenessDenominator UNTRUNCATED
 * @param basisLabel always {@link Completeness#BASIS_LABEL}
 * @param honestZero no walked file was matched by any active type domain
 * @param partialWalk the walk hit an {@code IOException} and the inventory is incomplete
 * @param extensionTruncation truncation metadata for {@code extensionCounts}
 * @param extractorTruncation truncation metadata for {@code extractorRows}
 * @param pathSamplesByExtractor at most {@link #PATH_SAMPLE_LIMIT} project-root-relative matched paths
 *                               per extractor, PERSISTED rather than re-derived so the sample cannot
 *                               vary with a later walk order (FR-017)
 * @param receiptSummary feature 533: the generation's skip-receipt summary, bound to the receipts sidecar by
 *                       digest; null (and omitted) on a census written before receipts existed
 * @since 345
 */
public record CoverageCensus(
        String generationId,
        List<ExtensionCount> extensionCounts,
        List<ExtractorRow> extractorRows,
        List<String> domainUnknownExtractors,
        int excludedByRuleCount,
        int unclaimedByAnyExtractorCount,
        int artifactPathsOutsideWalkCount,
        int completenessNumerator,
        int completenessDenominator,
        String basisLabel,
        boolean honestZero,
        boolean partialWalk,
        IndexingValidationSummary.Truncation extensionTruncation,
        IndexingValidationSummary.Truncation extractorTruncation,
        Map<String, List<String>> pathSamplesByExtractor,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        io.effective.retrieval.core.runtime.index.receipts.ReceiptSummary receiptSummary
) {

    /**
     * Every pre-533 call site: no receipt summary. A census without one reads as "receipts unavailable", never as
     * "nothing skipped" (feature 533, D8).
     */
    public CoverageCensus(String generationId, List<ExtensionCount> extensionCounts, List<ExtractorRow> extractorRows,
            List<String> domainUnknownExtractors, int excludedByRuleCount, int unclaimedByAnyExtractorCount,
            int artifactPathsOutsideWalkCount, int completenessNumerator, int completenessDenominator,
            String basisLabel, boolean honestZero, boolean partialWalk,
            IndexingValidationSummary.Truncation extensionTruncation,
            IndexingValidationSummary.Truncation extractorTruncation,
            Map<String, List<String>> pathSamplesByExtractor) {
        this(generationId, extensionCounts, extractorRows, domainUnknownExtractors, excludedByRuleCount,
                unclaimedByAnyExtractorCount, artifactPathsOutsideWalkCount, completenessNumerator,
                completenessDenominator, basisLabel, honestZero, partialWalk, extensionTruncation,
                extractorTruncation, pathSamplesByExtractor, null);
    }

    /**
     * Feature 533 (T018, FR-012a): this census with the run's receipt summary, and each extractor row's distinct
     * skipped-file count. A row whose plugin has no entry keeps a null count.
     */
    public CoverageCensus withReceipts(io.effective.retrieval.core.runtime.index.receipts.ReceiptSummary summary,
            Map<String, Integer> skippedFileCountByPlugin) {
        Map<String, Integer> counts = skippedFileCountByPlugin == null ? Map.of() : skippedFileCountByPlugin;
        List<ExtractorRow> rows = extractorRows.stream()
                .map(row -> new ExtractorRow(row.pluginId(), row.matchedFileCount(), row.artifactCount(),
                        row.runStatus(), row.domainState(), counts.get(row.pluginId())))
                .toList();
        return new CoverageCensus(generationId, extensionCounts, rows, domainUnknownExtractors, excludedByRuleCount,
                unclaimedByAnyExtractorCount, artifactPathsOutsideWalkCount, completenessNumerator,
                completenessDenominator, basisLabel, honestZero, partialWalk, extensionTruncation,
                extractorTruncation, pathSamplesByExtractor, summary);
    }

    /**
     * The census-schema MARKER value written by every index run under this feature.
     *
     * <p>Marker presence — not census presence — is what distinguishes a legacy load (FR-021: readable,
     * completeness {@code UNKNOWN}, NOT demoted) from a dropped census (FR-037: {@code INVALID} plus
     * {@code index.census_missing}). A generation that has neither is from before this feature; a
     * generation that has the marker and no census is one whose evidence base went missing.
     */
    public static final int CENSUS_SCHEMA_VERSION = 1;

    /**
     * The bound on each breakdown list, taken from {@code ManifestValidationSummaryMapper.MAX_ITEMS}
     * ({@code .../index/ManifestValidationSummaryMapper.java:31}) rather than invented. Duplicated
     * there and here rather than widening that private constant for a single caller.
     */
    public static final int MAX_ITEMS = 100;

    /**
     * The bound on each extractor's persisted path sample.
     *
     * <p>25, matching {@code DUPLICATE_ARTIFACT_SAMPLE_LIMIT} and {@code FRAMEWORK_VERSION_SAMPLE_LIMIT}
     * in {@code IndexingCoordinator} (`:119`, `:131`) — the same class, the same kind of "show the
     * reader enough to adjudicate" sample. The nearest {@code details}-map precedent is 5, which is too
     * few for someone deciding whether a coverage violation is real.
     */
    public static final int PATH_SAMPLE_LIMIT = 25;

    /** @see ExtractorRow#domainState() */
    public static final String DOMAIN_MATCHED_NONZERO = "matched-nonzero";

    /** @see ExtractorRow#domainState() */
    public static final String DOMAIN_MATCHED_ZERO = "matched-zero";

    /** @see ExtractorRow#domainState() */
    public static final String DOMAIN_UNKNOWN = "domain-unknown";

    public CoverageCensus {
        if (generationId == null || generationId.isBlank()) {
            throw new IllegalArgumentException("census generationId is required");
        }
        if (excludedByRuleCount < 0 || unclaimedByAnyExtractorCount < 0
                || artifactPathsOutsideWalkCount < 0 || completenessNumerator < 0
                || completenessDenominator < 0) {
            throw new IllegalArgumentException("census counts must be >= 0");
        }
        if (completenessNumerator > completenessDenominator) {
            throw new IllegalArgumentException("census numerator (" + completenessNumerator
                    + ") must be <= denominator (" + completenessDenominator
                    + "); the numerator is intersected with the denominator set");
        }
        if (basisLabel == null || basisLabel.isBlank()) {
            throw new IllegalArgumentException("basisLabel is required");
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
            throw new IllegalArgumentException("census breakdown lists are bounded at " + MAX_ITEMS);
        }
        // Every RETAINED domain-unknown row must be on the roster. The converse is deliberately NOT
        // enforced: a truncated extractorRows list can drop the row of an id the roster still carries,
        // and the roster is the cheaper, complete view of FR-013 (ids only, no counts).
        for (ExtractorRow row : extractorRows) {
            if (DOMAIN_UNKNOWN.equals(row.domainState()) && !domainUnknownExtractors.contains(row.pluginId())) {
                throw new IllegalArgumentException(
                        "domain-unknown row " + row.pluginId() + " is missing from domainUnknownExtractors");
            }
        }
        pathSamplesByExtractor = copySamples(pathSamplesByExtractor);
        // An ABSENT truncation defaults to "this list is all there was" sized from the list ITSELF, never
        // to a zero tuple: returnedItems is the one count that is knowable here, and a 0 beside a
        // non-empty list states that nothing was there. A truncated list can only reach this record with
        // its metadata attached (the projector builds the pair together), so the default is never asked
        // to describe a drop it cannot see.
        extensionTruncation = extensionTruncation == null
                ? IndexingValidationSummary.Truncation.complete(MAX_ITEMS, extensionCounts.size())
                : extensionTruncation;
        extractorTruncation = extractorTruncation == null
                ? IndexingValidationSummary.Truncation.complete(MAX_ITEMS, extractorRows.size())
                : extractorTruncation;
    }

    /**
     * The scalar spine with empty breakdowns — the shape US1 needs and US2 fills in.
     *
     * <p>The FR-034 scalars, the basis label and the path samples are produced on the index run's FIRST
     * pass, before any diagnostic is constructed, because the coverage ERROR must carry the census
     * figure in its MESSAGE at construction time: the read surfaces COPY that diagnostic rather than
     * rewriting it, so a figure absent at construction is absent everywhere.
     */
    public CoverageCensus(String generationId, List<ExtractorRow> extractorRows, int completenessNumerator,
            int completenessDenominator, boolean honestZero, boolean partialWalk,
            Map<String, List<String>> pathSamplesByExtractor) {
        // Both truncations are left to the compact constructor to size from the lists: the extension list
        // really is empty here (none), but extractorRows is not, and a zero tuple beside it would publish
        // the same false "nothing was there" the wire showed before this was fixed.
        this(generationId, List.of(), extractorRows, domainUnknownIn(extractorRows), 0, 0, 0,
                completenessNumerator, completenessDenominator, Completeness.BASIS_LABEL, honestZero,
                partialWalk, null, null, pathSamplesByExtractor);
    }

    /**
     * Distinct files the walk accepted. Derived rather than stored, because the derivation IS the
     * FR-005 disjointness claim: every accepted path is claimed by some active type domain or by none.
     */
    public int walkedFileCount() {
        return completenessDenominator + unclaimedByAnyExtractorCount;
    }

    /** The completeness field group this census supports (FR-034). */
    public Completeness completeness() {
        return Completeness.of(completenessNumerator, completenessDenominator, partialWalk);
    }

    /** The persisted, bounded matched-path sample for one extractor; empty when none was recorded. */
    public List<String> samplePathsFor(String pluginId) {
        return pathSamplesByExtractor.getOrDefault(pluginId, List.of());
    }

    private static List<String> domainUnknownIn(List<ExtractorRow> rows) {
        return rows == null ? List.of()
                : rows.stream().filter(row -> DOMAIN_UNKNOWN.equals(row.domainState()))
                        .map(ExtractorRow::pluginId).toList();
    }

    private static Map<String, List<String>> copySamples(Map<String, List<String>> samples) {
        if (samples == null || samples.isEmpty()) {
            return Map.of();
        }
        LinkedHashMap<String, List<String>> copy = new LinkedHashMap<>();
        samples.forEach((pluginId, paths) -> {
            List<String> bounded = List.copyOf(paths == null ? List.of() : paths);
            if (bounded.size() > PATH_SAMPLE_LIMIT) {
                throw new IllegalArgumentException("path sample for " + pluginId + " exceeds "
                        + PATH_SAMPLE_LIMIT + " entries; bound it at projection time, not at read time");
            }
            copy.put(pluginId, bounded);
        });
        return Map.copyOf(copy);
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
     * One per-extractor observation (FR-002, FR-012, FR-013).
     *
     * @param matchedFileCount how many walked files this extractor's declared type domain matched.
     *                         ABSENT ({@code null}), never {@code 0}, when the domain is undeterminable:
     *                         an undeterminable domain did not match zero files, it cannot be asked, and
     *                         a {@code 0} there would collapse FR-013 into FR-012
     * @param artifactCount the extractor's own artifact count for this generation
     * @param runStatus the extractor's own persisted status, verbatim — a row never implies a failure
     *                  that was not recorded
     * @param domainState one of {@link #DOMAIN_MATCHED_NONZERO}, {@link #DOMAIN_MATCHED_ZERO},
     *                    {@link #DOMAIN_UNKNOWN}
     * @param skippedFileCount feature 533: the distinct files this extractor's receipts name; null (and omitted)
     *                         when the generation has no receipt set
     */
    public record ExtractorRow(
            String pluginId,
            Integer matchedFileCount,
            int artifactCount,
            PluginRunStatus runStatus,
            String domainState,
            @com.fasterxml.jackson.annotation.JsonInclude(
                    com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            Integer skippedFileCount
    ) {
        /** Every pre-533 call site: no skipped-file count. */
        public ExtractorRow(String pluginId, Integer matchedFileCount, int artifactCount, PluginRunStatus runStatus,
                String domainState) {
            this(pluginId, matchedFileCount, artifactCount, runStatus, domainState, null);
        }

        public ExtractorRow {
            if (skippedFileCount != null && skippedFileCount < 0) {
                throw new IllegalArgumentException("skippedFileCount must be >= 0");
            }
            if (pluginId == null || pluginId.isBlank()) {
                throw new IllegalArgumentException("pluginId is required");
            }
            if (artifactCount < 0) {
                throw new IllegalArgumentException("artifactCount must be >= 0");
            }
            if (runStatus == null) {
                throw new IllegalArgumentException("runStatus is required");
            }
            if (!DOMAIN_MATCHED_NONZERO.equals(domainState) && !DOMAIN_MATCHED_ZERO.equals(domainState)
                    && !DOMAIN_UNKNOWN.equals(domainState)) {
                throw new IllegalArgumentException("unknown domainState: " + domainState);
            }
            if (DOMAIN_UNKNOWN.equals(domainState) && matchedFileCount != null) {
                throw new IllegalArgumentException(
                        "an undeterminable type domain has NO matched file count, not zero");
            }
            if (!DOMAIN_UNKNOWN.equals(domainState)) {
                if (matchedFileCount == null) {
                    throw new IllegalArgumentException("a resolved type domain must publish its match count");
                }
                if (matchedFileCount < 0) {
                    throw new IllegalArgumentException("matchedFileCount must be >= 0");
                }
                if (DOMAIN_MATCHED_NONZERO.equals(domainState) && matchedFileCount == 0) {
                    throw new IllegalArgumentException("matched-nonzero requires a positive match count");
                }
                if (DOMAIN_MATCHED_ZERO.equals(domainState) && matchedFileCount != 0) {
                    throw new IllegalArgumentException("matched-zero requires a zero match count");
                }
            }
        }

        /** True when this extractor's domain matched at least one walked file (FR-014/FR-015's conjunct). */
        public boolean matchedAtLeastOneFile() {
            return DOMAIN_MATCHED_NONZERO.equals(domainState);
        }
    }
}
