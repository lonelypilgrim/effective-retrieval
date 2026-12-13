package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.CensusSummary;
import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 345 — the SERVE-TIME coverage verdict: does this generation get to call itself fresh?
 *
 * <p>Reads the persisted census and the persisted {@code activePlugins} roster and NOTHING else. Never
 * the live filesystem, never the reading process's plugin set (FR-017 / FR-036). Two reads of one
 * persisted generation therefore return identical field values and identical element order, which is
 * what makes {@code action=reindex} and {@code action=inspect} able to agree at all.
 *
 * <h2>Single producer</h2>
 *
 * <p>This class is the ONLY producer of {@code index.coverage_violation},
 * {@code index.coverage_empty_extractor}, {@code index.honest_zero} and {@code index.census_missing}.
 * They are overlaid onto the served status and are NEVER written into
 * {@link IndexingManifest#diagnostics()}. That is feature 337's own shape — the verdict is built from
 * the persisted manifest and overlaid at the serving join, with nothing persisted into the manifest's
 * diagnostic list — and here it is decisive rather than stylistic: exactly one violation per generation
 * is required, and three of the five {@code IndexingManifest} construction sites are never saved at
 * all, so a persist-time producer could not emit for them.
 *
 * <p>Consequence worth holding onto: a test that wants to observe one of these codes asserts it on the
 * SERVED status, never on the persisted manifest.
 *
 * <h2>What demotes and what does not</h2>
 *
 * <ul>
 *   <li>FR-014 — an active extractor's persisted {@code runStatus} is {@code FAILED} AND its domain
 *       matched at least one walked file. In practice this is an artifact-extractor-throw predicate:
 *       {@code FAILED} is only reachable with zero artifacts AND zero links, and the link-extraction
 *       catch reinstates cached links first, so a link-extractor throw usually yields {@code PARTIAL}.</li>
 *   <li>FR-015 — the generation published zero artifacts AND at least one walked file was matched.</li>
 *   <li>FR-037 — the census-schema marker is present and the census is absent or bound to another
 *       generation.</li>
 * </ul>
 *
 * <p>Everything else is an observation. A matched-but-empty extractor on a healthy run is a WARN and
 * never a demotion (FR-009): the spec's measured inventory has six of sixteen domain-declaring default
 * extractors hitting that on a HEALTHY tree, so demoting there would call nearly every corpus INVALID.
 * A low-but-non-zero completeness ratio never demotes either (FR-030).
 *
 * @since 345
 */
public final class CoverageVerdictEvaluator {

    /** The new aggregate token (FR-031). A terminal, published state — never an in-flight one. */
    public static final String INVALID = "INVALID";

    /**
     * The FR-035 total order, LEAST severe first:
     * {@code FRESH < CURRENT < STALE < PARTIAL < INVALID < FAILED < INCOMPATIBLE < NOT_INDEXED}.
     *
     * <p>{@code CURRENT} is the {@link io.effective.retrieval.core.api.model.GenerationFreshnessState}
     * spelling of the same "this generation is the current one" claim that {@code FRESH} makes on the
     * status wire; it is listed so a status carrying the enum spelling is ranked rather than treated as
     * unrecognised. It sits immediately above {@code FRESH} so a join of the two never reports the
     * *less* specific token — the only join this feature performs is against {@code INVALID}, which
     * outranks both.
     *
     * <p>A token outside this list is left alone rather than guessed at (see {@link #moreSevere}).
     */
    private static final List<String> SEVERITY_ORDER =
            List.of("FRESH", "CURRENT", "STALE", "PARTIAL", INVALID, "FAILED", "INCOMPATIBLE", "NOT_INDEXED");

    private static final String PRODUCER = "core-runtime";

    private CoverageVerdictEvaluator() {
    }

    /**
     * The overlay this feature contributes to a served status.
     *
     * @param demotesToInvalid true when a demoting rule fired. Whether the AGGREGATE actually becomes
     *                         {@code INVALID} is a separate question answered by {@link #aggregate}:
     *                         a losing demoter keeps its diagnostic but not the field
     * @param diagnostics the coverage diagnostics for this generation, in a stable order. Never
     *                    persisted, always overlaid
     * @param completeness the completeness field group; {@link Completeness#UNKNOWN} whenever no census
     *                     backs it
     * @param censusSummary the bounded routine-poll projection, or {@code null} when no census is bound
     */
    public record Verdict(
            boolean demotesToInvalid,
            List<Diagnostic> diagnostics,
            Completeness completeness,
            CensusSummary censusSummary
    ) {
        public Verdict {
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        }
    }

    /**
     * The verdict for a generation still being written — an {@code ACCEPTED} or {@code RUNNING} job.
     *
     * <p>No verdict is produced and completeness is {@code UNKNOWN}: never a numeric value, never
     * {@code 0%} (FR-018 / FR-023). A partially written generation has not failed to cover anything
     * yet, and FR-016 would otherwise mis-diagnose it as an honest zero.
     */
    public static Verdict inFlight() {
        return new Verdict(false, List.of(), Completeness.unknown(), null);
    }

    /** Evaluates one persisted generation. A {@code null} manifest is treated as nothing bound. */
    public static Verdict evaluate(IndexingManifest manifest) {
        if (manifest == null) {
            return inFlight();
        }
        // D14: the concurrent-call stub is zero artifacts with an empty roster and NO partial work. It
        // is not a generation, it is a refusal to start one, and judging it would be judging a run that
        // is still being written (FR-018).
        if (hasCode(manifest.diagnostics(), "index.concurrent_call")) {
            return new Verdict(false, List.of(), Completeness.unknown(), null);
        }
        // FR-021: no marker ⇒ persisted before this feature. Readable, UNKNOWN, and NOT demoted. This
        // is also the convenience-overload default, which is what keeps every pre-feature fixture legal.
        if (manifest.censusSchemaVersion() == null) {
            return new Verdict(false, List.of(), Completeness.unknown(), null);
        }
        CoverageCensus census = manifest.coverageCensus();
        if (!structurallyValid(manifest, census)) {
            return new Verdict(true, List.of(censusMissing(manifest)), Completeness.unknown(), null);
        }
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<CoverageCensus.ExtractorRow> matched = census.extractorRows().stream()
                .filter(CoverageCensus.ExtractorRow::matchedAtLeastOneFile)
                .toList();
        List<CoverageCensus.ExtractorRow> recordedFailures = matched.stream()
                .filter(row -> row.runStatus() == PluginRunStatus.FAILED)
                .toList();
        boolean wholeIndexZero = manifest.artifactCount() == 0 && !matched.isEmpty();
        boolean recordedFailure = !recordedFailures.isEmpty();

        if (wholeIndexZero || recordedFailure) {
            // ONE diagnostic per generation carrying a row per named extractor — never one diagnostic
            // per extractor, which would report a self-inflicted duplicate code and spend the whole MCP
            // diagnostics budget on a single violation of a many-extractor tree.
            diagnostics.add(violation(manifest, census,
                    wholeIndexZero ? matched : recordedFailures, wholeIndexZero, recordedFailure));
        } else if (manifest.artifactCount() == 0 && census.completenessDenominator() == 0) {
            // FR-016: zero artifacts and nothing claimed. A valid, empty index — the aggregate must be
            // byte-identical to what this tree reported before feature 345. The INFO code is stripped
            // from every MCP payload, so the census summary's boolean is the only carrier there.
            diagnostics.add(honestZero(manifest));
        }
        // FR-009, independent of the above: an extractor that matched files, produced nothing, and did
        // not fail is an OBSERVATION. Core can see a plugin's declared file-name globs but not its
        // effective read scope, so this is the one thing it can honestly say.
        for (CoverageCensus.ExtractorRow row : matched) {
            if (row.artifactCount() == 0 && row.runStatus() != PluginRunStatus.FAILED) {
                diagnostics.add(emptyExtractor(manifest, row));
            }
        }
        return new Verdict(wholeIndexZero || recordedFailure, List.copyOf(diagnostics),
                census.completeness(), summarize(census));
    }

    /**
     * The FR-035 join: the more severe of two aggregate tokens.
     *
     * <p>An unrecognised token wins over nothing — it is returned unchanged rather than replaced by a
     * guess, so a value this feature has no opinion about (a later addition, or MCP's own
     * {@code "INDEXING"}) is never silently overwritten.
     */
    public static String moreSevere(String left, String right) {
        // Guarded before indexOf: SEVERITY_ORDER is an immutable list and List.of(...).indexOf(null)
        // THROWS rather than returning -1, so a status with no freshness token yet would blow up here
        // instead of taking the "unrecognised token" path below.
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        int leftRank = SEVERITY_ORDER.indexOf(left);
        int rightRank = SEVERITY_ORDER.indexOf(right);
        if (leftRank < 0 || rightRank < 0) {
            // An unrecognised token on EITHER side wins over nothing: the recognised side is not allowed
            // to overwrite a value this feature has no opinion about. `left` is non-null here (guarded
            // above), so returning it is unconditional.
            return left;
        }
        return leftRank >= rightRank ? left : right;
    }

    /**
     * Feature 345 (final-review C1) — did {@code loadStoredIndex} OPEN this generation?
     *
     * <p>The three terminal load/bind gates on the production wiring — {@code McpRetrievalFacade}'s
     * {@code indexProject} and {@code indexStatus(Path)} reconciliations, its {@code switchProject}, its
     * STALE_LOCK recovery backstop, and {@code RetrievalCliFacade.switchProject} — all ask this one
     * question and historically all spelled it {@code "FRESH".equals(loaded.freshness())}. That spelling
     * is wrong for {@code INVALID}: it maps a generation that opened, bound and is perfectly readable
     * onto "the on-disk index cannot be read" (MCP) or onto "no FRESH on-disk index exists; index this
     * project before switching to it" (both switch surfaces). FR-032's rule is publish-with-a-label
     * rather than refuse, and FR-038 requires the aggregate to survive every terminal gate on the way to
     * the wire — so an {@code INVALID} generation MUST be bindable, or every read surface answers
     * {@code not_indexed} for the exact generation this feature exists to describe.
     *
     * <p>Stated ONCE, here, rather than per facade: the defect this replaces was a predicate widened at
     * two of its call sites and missed at the others, and a shared predicate is the only shape in which
     * that cannot happen again. {@code InvalidFreshnessConsumerInventoryTest} pins that no facade
     * re-grows a local copy.
     *
     * @param freshness the aggregate a {@code loadStoredIndex} call returned
     */
    public static boolean loadedSuccessfully(String freshness) {
        return "FRESH".equals(freshness) || INVALID.equals(freshness);
    }

    /**
     * Feature 345 (final review round 3, C2) — is this generation's ACTIVE snapshot the served one?
     *
     * <p>Distinct from {@link #loadedSuccessfully(String)}, which asks whether a generation OPENED. This
     * asks whether a reader may walk its graph, and the two differ on exactly one shape: a generation
     * that is both {@code STALE} (or drifted, or implausible) and coverage-violating publishes
     * {@code INVALID}, because {@code INVALID} outranks the others in FR-035's total order — so
     * {@code loadedSuccessfully} alone would silently re-open a mismatched snapshot to graph walks that
     * the {@code "FRESH"} literal was correctly fencing off.
     *
     * <p>The question it really answers is <em>"would this generation have published {@code FRESH} but
     * for the coverage verdict?"</em>. It is answered from the diagnostics rather than by re-deriving the
     * pre-join aggregate, because the losing demoter's diagnostic is the only place that survives
     * (FR-035) and {@code status()} can add exactly three non-coverage ones.
     *
     * <p>Why this exists at all: {@code search_artifacts} gated graph expansion on the bare literal
     * {@code "FRESH"}, so the coverage demotion silently switched feature 314's default-ON expansion OFF
     * — measured at 34 → 14 results on one karaf query — and published the pre-existing
     * {@code search.graph_expansion_skipped} code for a reason that code never meant, which FR-029
     * forbids. The snapshot of a merely-incomplete generation matches the served generation exactly, so
     * there was never a mismatch to fence off.
     *
     * @param freshness the served aggregate
     * @param statusDiagnostics the served status diagnostics; {@code null} is treated as none
     */
    public static boolean freshButForCoverage(String freshness, List<Diagnostic> statusDiagnostics) {
        if ("FRESH".equals(freshness)) {
            return true;
        }
        if (!INVALID.equals(freshness)) {
            return false;
        }
        return !hasCode(statusDiagnostics, "retrieval.stale_generation")
                && !hasCode(statusDiagnostics, "chain.generation_drift")
                && !hasCode(statusDiagnostics, IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM);
    }

    /**
     * The aggregate a status should publish once this verdict is applied. A LOSING demoter keeps its
     * diagnostic even though it loses the field (SC-014) — the caller overlays
     * {@link Verdict#diagnostics()} regardless of what this returns.
     */
    public static String aggregate(String currentFreshness, Verdict verdict) {
        return verdict != null && verdict.demotesToInvalid()
                ? moreSevere(currentFreshness, INVALID) : currentFreshness;
    }

    /** The bounded routine-poll projection of a census (the wire-facing summary). */
    public static CensusSummary summarize(CoverageCensus census) {
        if (census == null) {
            return null;
        }
        List<CensusSummary.ExtensionCount> extensions = census.extensionCounts().stream()
                .map(entry -> new CensusSummary.ExtensionCount(entry.extension(), entry.walkedFileCount()))
                .toList();
        List<CensusSummary.ExtractorRow> rows = census.extractorRows().stream()
                .map(row -> new CensusSummary.ExtractorRow(row.pluginId(), row.matchedFileCount(),
                        row.artifactCount(), row.runStatus().name(), row.domainState()))
                .toList();
        // FR-004: the per-extension list is a PARTITION of the accepted walk, so the walked files the
        // dropped tail accounted for are exactly the difference between the untruncated scalar and the
        // bounded list's sum. Derived, never re-summed into the scalar — the arrow points one way.
        int retainedExtensionFiles = extensions.stream()
                .mapToInt(CensusSummary.ExtensionCount::walkedFileCount).sum();
        return new CensusSummary(census.walkedFileCount(), census.completenessNumerator(),
                census.completenessDenominator(), census.excludedByRuleCount(),
                census.unclaimedByAnyExtractorCount(), census.honestZero(), census.partialWalk(),
                extensions,
                remainder(census.extensionTruncation(), census.walkedFileCount() - retainedExtensionFiles),
                rows, remainder(census.extractorTruncation(), null),
                census.domainUnknownExtractors(), census.extensionTruncation(),
                census.extractorTruncation());
    }

    // ------------------------------------------------------------------ internals

    /**
     * FR-037's narrowed trigger: the census component is absent, or STRUCTURALLY invalid — its
     * {@code generationId} does not equal the manifest's.
     *
     * <p>A torn manifest JSON is deliberately NOT this case: it throws from the manifest store before
     * any census rule runs, so this guard only ever sees a file that parsed.
     */
    private static boolean structurallyValid(IndexingManifest manifest, CoverageCensus census) {
        return census != null && manifest.generationId().equals(census.generationId());
    }

    private static Diagnostic violation(IndexingManifest manifest, CoverageCensus census,
            List<CoverageCensus.ExtractorRow> named, boolean wholeIndexZero, boolean recordedFailure) {
        String kind = wholeIndexZero && recordedFailure
                ? IndexDiagnosticCodes.COVERAGE_KIND_RECORDED_FAILURE_AND_WHOLE_INDEX_ZERO
                : wholeIndexZero
                        ? IndexDiagnosticCodes.COVERAGE_KIND_WHOLE_INDEX_ZERO
                        : IndexDiagnosticCodes.COVERAGE_KIND_RECORDED_FAILURE;
        List<Map<String, Object>> rows = named.stream().map(row -> extractorDetail(census, row)).toList();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND, kind);
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_GENERATION_ARTIFACT_COUNT, manifest.artifactCount());
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS, rows);
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_NUMERATOR, census.completenessNumerator());
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_DENOMINATOR, census.completenessDenominator());
        // FR-033: the census figure is in the MESSAGE, at construction time. The four constrained read
        // surfaces COPY this diagnostic rather than rewriting it, so a figure absent here is absent
        // everywhere — the agent would be told the answer is unreliable without being told how much of
        // the project was actually indexed.
        String message = "This generation published " + manifest.artifactCount()
                + " artifact(s), and only " + census.completenessNumerator() + " of "
                + census.completenessDenominator()
                + " file(s) an active extractor's declared type domain matched contributed anything. "
                + (wholeIndexZero
                        ? "Extractors whose type domain matched files but which produced nothing: "
                        : "Extractors whose run failed while their type domain matched files: ")
                + named.stream().map(CoverageCensus.ExtractorRow::pluginId).toList()
                + ". Treat this generation as an unreliable answer to what is in this project.";
        return new Diagnostic(IndexDiagnosticCodes.COVERAGE_VIOLATION, DiagnosticSeverity.ERROR, message,
                List.of(),
                // RC-002: no invented line location. The subject is a file inventory, not a source
                // construct, and the bounded path sample rides the extractor rows instead.
                null, List.of(),
                "Re-index the project (index --force). If the count stays zero, check that the "
                        + "retrieval-profile.yml source roots point at the files listed in samplePaths.",
                manifest.generationId(), PRODUCER, Map.copyOf(details));
    }

    private static Map<String, Object> extractorDetail(CoverageCensus census,
            CoverageCensus.ExtractorRow row) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID, row.pluginId());
        detail.put(IndexDiagnosticCodes.COVERAGE_DETAIL_MATCHED_FILE_COUNT, row.matchedFileCount());
        detail.put(IndexDiagnosticCodes.COVERAGE_DETAIL_ARTIFACT_COUNT, row.artifactCount());
        // Verbatim, so a row never implies a failure that was not recorded.
        detail.put(IndexDiagnosticCodes.COVERAGE_DETAIL_RUN_STATUS, row.runStatus().name());
        detail.put(IndexDiagnosticCodes.COVERAGE_DETAIL_SAMPLE_PATHS, census.samplePathsFor(row.pluginId()));
        return Map.copyOf(detail);
    }

    private static Diagnostic emptyExtractor(IndexingManifest manifest, CoverageCensus.ExtractorRow row) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID, row.pluginId());
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_MATCHED_FILE_COUNT, row.matchedFileCount());
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_RUN_STATUS, row.runStatus().name());
        return new Diagnostic(IndexDiagnosticCodes.COVERAGE_EMPTY_EXTRACTOR, DiagnosticSeverity.WARN,
                "Extractor " + row.pluginId() + " matched " + row.matchedFileCount()
                        + " file(s) by its declared file patterns and produced no artifacts (run status "
                        + row.runStatus() + "). This is an observation, not a fault: the declared patterns "
                        + "are a file-NAME glob and are not the extractor's effective read scope.",
                List.of(), null, List.of(),
                "If those files should have been indexed, check this plugin's configured roots and "
                        + "settings in retrieval-profile.yml.",
                manifest.generationId(), PRODUCER, Map.copyOf(details));
    }

    private static Diagnostic honestZero(IndexingManifest manifest) {
        return new Diagnostic(IndexDiagnosticCodes.HONEST_ZERO, DiagnosticSeverity.INFO,
                "This generation holds no artifacts and no walked file was claimed by any active "
                        + "extractor's declared type domain. That is a valid, empty index rather than a "
                        + "coverage failure.",
                List.of(), null, List.of(),
                "No action needed. Add a plugin that claims the file types in this project if you "
                        + "expected artifacts.",
                manifest.generationId(), PRODUCER,
                Map.of(IndexDiagnosticCodes.COVERAGE_DETAIL_GENERATION_ARTIFACT_COUNT,
                        manifest.artifactCount()));
    }

    private static Diagnostic censusMissing(IndexingManifest manifest) {
        return new Diagnostic(IndexDiagnosticCodes.CENSUS_MISSING, DiagnosticSeverity.ERROR,
                "This generation is marked as carrying a coverage census, but the census is absent or "
                        + "bound to another generation. Its coverage cannot be established, so it must "
                        + "not report itself as fresh.",
                List.of(), null, List.of(),
                "Re-index the project (index --force) to rebuild the generation and its census.",
                manifest.generationId(), PRODUCER, Map.of());
    }

    private static CensusSummary.Remainder remainder(
            io.effective.retrieval.core.api.model.IndexingValidationSummary.Truncation truncation,
            Integer walkedFileCountOmitted) {
        // FR-004: a bounded list plus its remainder still sums to the untruncated total. An untruncated
        // list has no remainder at all rather than a zero one, so a reader cannot mistake "nothing was
        // dropped" for "something was dropped and counted zero".
        if (truncation == null || truncation.omittedItems() == 0) {
            return null;
        }
        return new CensusSummary.Remainder(truncation.omittedItems(), walkedFileCountOmitted);
    }

    private static boolean hasCode(List<Diagnostic> diagnostics, String code) {
        return diagnostics != null
                && diagnostics.stream().anyMatch(d -> d != null && code.equals(d.code()));
    }
}
