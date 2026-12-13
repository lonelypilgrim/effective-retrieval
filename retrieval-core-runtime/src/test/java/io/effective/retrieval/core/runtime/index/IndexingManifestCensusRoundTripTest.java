package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T010, TQ-011) — the census and the census-schema marker survive a real
 * {@link IndexingManifestStore} write/read, and the three marker/census combinations of the
 * coverage-census contract table each deserialize into the outcome that table names.
 *
 * <p>The store is deliberately the real one rather than a hand-rolled {@code ObjectMapper}: the
 * question is whether the PERSISTED manifest carries these components, and a mapper configured in the
 * test could differ from the mapper the product uses.
 */
class IndexingManifestCensusRoundTripTest {

    private static final IndexingManifestStore STORE = new IndexingManifestStore();

    private static CoverageCensus.ExtractorRow row(String pluginId, Integer matched, int artifacts,
            PluginRunStatus runStatus, String domainState) {
        return new CoverageCensus.ExtractorRow(pluginId, matched, artifacts, runStatus, domainState);
    }

    private static CoverageCensus census(String generationId) {
        return new CoverageCensus(generationId,
                List.of(new CoverageCensus.ExtensionCount(".java", 262),
                        new CoverageCensus.ExtensionCount(".xml", 14)),
                List.of(row("alpha", 262, 0, PluginRunStatus.COMPLETED, CoverageCensus.DOMAIN_MATCHED_NONZERO),
                        row("beta", 0, 0, PluginRunStatus.COMPLETED, CoverageCensus.DOMAIN_MATCHED_ZERO),
                        row("gamma", null, 0, PluginRunStatus.COMPLETED, CoverageCensus.DOMAIN_UNKNOWN)),
                List.of("gamma"), 3, 14, 2, 0, 262,
                io.effective.retrieval.core.api.model.Completeness.BASIS_LABEL, false, false,
                // An untruncated list uses Truncation.complete(maxItems, itemCount) and NOT .none(), which
                // is the empty-list factory: .none() asserts originalItems == 0, and beside the two
                // extension entries and three extractor rows above that is a false statement which
                // survived a round trip perfectly well and shipped to the wire. The counts here describe
                // the lists they accompany.
                IndexingValidationSummary.Truncation.complete(CoverageCensus.MAX_ITEMS, 2),
                IndexingValidationSummary.Truncation.complete(CoverageCensus.MAX_ITEMS, 3),
                Map.of("alpha", List.of("app/domain/LedgerEntry.java", "app/domain/PostingRule.java")));
    }

    private static IndexingManifest manifest(String generationId, Integer marker, CoverageCensus census) {
        return new IndexingManifest(generationId, 0, Map.of(),
                List.of(new PluginStatus("alpha", "1.0.0", PluginRunStatus.COMPLETED, 0, 0, List.of())),
                List.of(), List.of(), "2026-08-16T00:00:00Z", Map.of(), Map.of(), 0, Map.of(),
                List.of("alpha"), 0L, null, Map.of(), null, null, null, marker, census);
    }

    private static IndexingManifest roundTrip(Path dir, IndexingManifest manifest) {
        Path file = dir.resolve("index-manifest.json");
        STORE.save(file, manifest);
        return STORE.load(file).orElseThrow();
    }

    @Test
    void theCensusAndTheMarkerSurviveTheStore(@TempDir Path dir) {
        IndexingManifest loaded = roundTrip(dir,
                manifest("gen-1", CoverageCensus.CENSUS_SCHEMA_VERSION, census("gen-1")));

        assertThat(loaded.censusSchemaVersion()).isEqualTo(CoverageCensus.CENSUS_SCHEMA_VERSION);
        assertThat(loaded.coverageCensus()).isEqualTo(census("gen-1"));
        // Element ORDER is part of FR-017's determinism claim, not only membership.
        assertThat(loaded.coverageCensus().extractorRows()).extracting(CoverageCensus.ExtractorRow::pluginId)
                .containsExactly("alpha", "beta", "gamma");
        assertThat(loaded.coverageCensus().pathSamplesByExtractor().get("alpha"))
                .containsExactly("app/domain/LedgerEntry.java", "app/domain/PostingRule.java");
    }

    @Test
    void anUndeterminableDomainRowKeepsItsMatchedCountABSENTAcrossTheStore(@TempDir Path dir) {
        // Gate optional 2: null, never 0. A 0 here would read as "matched nothing" (FR-012) rather than
        // "cannot be asked" (FR-013), and Jackson defaulting an absent int to 0 is exactly how that
        // distinction gets silently lost on the way through disk.
        IndexingManifest loaded = roundTrip(dir,
                manifest("gen-1", CoverageCensus.CENSUS_SCHEMA_VERSION, census("gen-1")));

        CoverageCensus.ExtractorRow gamma = loaded.coverageCensus().extractorRows().stream()
                .filter(r -> "gamma".equals(r.pluginId())).findFirst().orElseThrow();
        assertThat(gamma.matchedFileCount()).isNull();
        assertThat(gamma.domainState()).isEqualTo(CoverageCensus.DOMAIN_UNKNOWN);
        // The roster and the rows must agree: an id is on the roster iff its row is domain-unknown.
        assertThat(loaded.coverageCensus().domainUnknownExtractors()).containsExactly("gamma");
    }

    @Test
    void aPreFeatureManifestStillDeserializesAndIsNotDemoted(@TempDir Path dir) throws IOException {
        // FR-021 / SC-006. The fixture is written as RAW JSON with neither key, the way a manifest
        // persisted before this feature actually looks on disk — building it through the new record and
        // passing nulls would prove only that nulls survive, not that ABSENT keys do.
        Path file = dir.resolve("index-manifest.json");
        Files.writeString(file, """
                {
                  "generationId" : "gen-legacy",
                  "artifactCount" : 12,
                  "kindCounts" : { "java.class" : 12 },
                  "pluginStatuses" : [ ],
                  "diagnostics" : [ ],
                  "diagnosticSummaries" : [ ],
                  "completedAt" : "2026-08-01T00:00:00Z",
                  "rootOriginCounts" : { },
                  "profileRoots" : { },
                  "linkCount" : 0,
                  "linkTypeCounts" : { },
                  "activePlugins" : [ "alpha" ],
                  "elapsedMillis" : 0
                }
                """);

        IndexingManifest loaded = STORE.load(file).orElseThrow();

        assertThat(loaded.generationId()).isEqualTo("gen-legacy");
        assertThat(loaded.artifactCount()).isEqualTo(12);
        assertThat(loaded.censusSchemaVersion()).isNull();
        assertThat(loaded.coverageCensus()).isNull();
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(loaded);
        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(verdict.diagnostics()).isEmpty();
        assertThat(verdict.completeness().value()).isEqualTo("UNKNOWN");
    }

    @Test
    void markerPresentWithNoCensusIsStructurallyValidJsonThatFailsClosed(@TempDir Path dir)
            throws IOException {
        // R6 / FR-037, written the way 174's fingerprint-less manifest fixtures are: the file PARSES,
        // so IndexingManifestStore does not throw, and the demotion is therefore a rule this feature
        // applies rather than an exception someone else already raised.
        Path file = dir.resolve("index-manifest.json");
        Files.writeString(file, """
                {
                  "generationId" : "gen-marked",
                  "artifactCount" : 0,
                  "kindCounts" : { },
                  "pluginStatuses" : [ ],
                  "diagnostics" : [ ],
                  "diagnosticSummaries" : [ ],
                  "completedAt" : "2026-08-16T00:00:00Z",
                  "rootOriginCounts" : { },
                  "profileRoots" : { },
                  "linkCount" : 0,
                  "linkTypeCounts" : { },
                  "activePlugins" : [ "alpha" ],
                  "elapsedMillis" : 0,
                  "censusSchemaVersion" : 1
                }
                """);

        IndexingManifest loaded = STORE.load(file).orElseThrow();

        assertThat(loaded.censusSchemaVersion()).isEqualTo(CoverageCensus.CENSUS_SCHEMA_VERSION);
        assertThat(loaded.coverageCensus()).isNull();
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(loaded);
        assertThat(verdict.demotesToInvalid()).isTrue();
        assertThat(verdict.diagnostics()).extracting(io.effective.retrieval.core.api.model.Diagnostic::code)
                .containsExactly(IndexDiagnosticCodes.CENSUS_MISSING);
    }

    @Test
    void aRoundTrippedCensusYieldsAByteIdenticalVerdict(@TempDir Path dir) {
        // SC-007: the persisted form, not the in-memory one, is what serve time reads.
        IndexingManifest source = manifest("gen-1", CoverageCensus.CENSUS_SCHEMA_VERSION, census("gen-1"));

        assertThat(CoverageVerdictEvaluator.evaluate(roundTrip(dir, source)))
                .isEqualTo(CoverageVerdictEvaluator.evaluate(source));
    }
}
