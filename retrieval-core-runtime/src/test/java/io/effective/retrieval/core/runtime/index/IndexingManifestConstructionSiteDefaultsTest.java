package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T017b) — the two {@link IndexingManifest} constructions that nothing else in this
 * feature locks: the convenience overloads, and the 337 shrink-REFUSAL manifest.
 *
 * <p>Both were, before this file, defended by nothing. The NOOP branches have their own test (A7) and
 * the real run manifest has US1's; a defaulted overload and a fifth construction site could each pick
 * an answer nobody chose and every other test in the feature would still pass.
 */
class IndexingManifestConstructionSiteDefaultsTest {

    // ================================================================ cell 1: overload defaults

    /**
     * Cell 1 — the pinned convenience-overload default is the LEGACY path: census-schema marker ABSENT
     * and census NULL, so the evaluator returns not-INVALID (FR-021).
     *
     * <p>This is what makes "the 118 test-side {@code new IndexingManifest(...)} calls across 82 files
     * need no edit" true. Defaulting the marker to PRESENT with a null census is exactly FR-037's
     * marker-present / census-absent demotion shape, so every one of those pre-feature fixtures would
     * deserialize into an INVALID generation at once — a red suite with nothing wrong with the
     * fixtures.
     */
    @Test
    void everyConvenienceOverloadDefaultsToTheLegacyMarkerAbsentCensusNullPath() {
        List<IndexingManifest> throughOverloads = List.of(
                // 6-arg (IndexingManifest.java:122)
                new IndexingManifest("gen-a", 0, Map.of(), List.of(), List.of(), "2026-08-16T00:00:00Z"),
                // 8-arg (:134)
                new IndexingManifest("gen-b", 0, Map.of(), List.of(), List.of(), "2026-08-16T00:00:00Z",
                        Map.of(), Map.of()),
                // 9-arg (:148)
                new IndexingManifest("gen-c", 0, Map.of(), List.of(), List.of(), List.of(),
                        "2026-08-16T00:00:00Z", Map.of(), Map.of()),
                // 13-arg (:76) — the shape the shrink refusal used before T017a
                new IndexingManifest("gen-d", 0, Map.of(), List.of(), List.of(), List.of(),
                        "2026-08-16T00:00:00Z", Map.of(), Map.of(), 0, Map.of(), List.of(), 0L),
                // 14-arg (:55) — the shape the no-prior NOOP branch uses
                new IndexingManifest("gen-e", 0, Map.of(), List.of(), List.of(), List.of(),
                        "2026-08-16T00:00:00Z", Map.of(), Map.of(), 0, Map.of(), List.of(), 0L, 0),
                // 15-arg (:100) — the pre-174 canonical shape
                new IndexingManifest("gen-f", 0, Map.of(), List.of(), List.of(), List.of(),
                        "2026-08-16T00:00:00Z", Map.of(), Map.of(), 0, Map.of(), List.of(), 0L, 0, Map.of()));

        assertThat(throughOverloads).allSatisfy(manifest -> {
            assertThat(manifest.censusSchemaVersion()).isNull();
            assertThat(manifest.coverageCensus()).isNull();
            CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest);
            assertThat(verdict.demotesToInvalid()).isFalse();
            assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
            assertThat(verdict.diagnostics()).isEmpty();
            assertThat(verdict.completeness().value()).isEqualTo("UNKNOWN");
        });
    }

    @Test
    void theOldEighteenArgCanonicalShapeAlsoDefaultsToTheLegacyPath() {
        // The pre-345 canonical call shape (ending in producerBuild), kept as an overload so the two
        // production sites that use it — the real run manifest and the NOOP prior rebuild — compile
        // unchanged until their own tasks thread the census through.
        IndexingManifest manifest = new IndexingManifest("gen-g", 0, Map.of(), List.of(), List.of(),
                List.of(), "2026-08-16T00:00:00Z", Map.of(), Map.of(), 0, Map.of(), List.of(), 0L, 0,
                Map.of(), "schema-1", "10.2", "build-1");

        assertThat(manifest.censusSchemaVersion()).isNull();
        assertThat(manifest.coverageCensus()).isNull();
        assertThat(CoverageVerdictEvaluator.evaluate(manifest).demotesToInvalid()).isFalse();
    }

    // ================================================================ cells 2 and 3: shrink refusal

    /** Emits one artifact per declared name; the second run emits only the first — an unaccounted loss. */
    private static final class ShrinkingExtractor implements ArtifactExtractor {
        private final AtomicInteger runs = new AtomicInteger();

        @Override
        public List<Artifact> extract(Path root, io.effective.retrieval.core.api.plugin.ExtractionContext ctx) {
            int run = runs.incrementAndGet();
            List<String> names = run == 1 ? List.of("Alpha", "Beta", "Gamma", "Delta") : List.of("Alpha");
            return names.stream().map(IndexingManifestConstructionSiteDefaultsTest::artifact).toList();
        }
    }

    private static Artifact artifact(String name) {
        Evidence evidence = new Evidence("census-fixture", "src/" + name + ".java", 1, 2, name,
                "fixture", Confidence.EXACT);
        return new Artifact("java.class:" + name, "java.class", "app", name, "app." + name,
                "summary " + name, name + " search", "src/" + name + ".java:L1-L2", Map.of(),
                "census-fixture", "fixture-generation", List.of(evidence));
    }

    /**
     * The extractor instance is created ONCE and captured, never {@code new}-ed inside
     * {@code artifactExtractors()}: that accessor is called on every run, so a fresh instance would
     * reset the run counter and BOTH runs would emit four artifacts. The fixture would then shrink by
     * nothing, no refusal would fire, and the two cells below would be asserting against an ordinary
     * successful re-index while looking exactly as if they had exercised the refusal path.
     */
    private static RetrievalPlugin plugin() {
        ArtifactExtractor extractor = new ShrinkingExtractor();
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("census-fixture", "0.1.0", List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of(extractor);
            }
        };
    }

    private static void writeSources(Path root) throws IOException {
        Files.createDirectories(root.resolve("src"));
        for (String name : List.of("Alpha", "Beta", "Gamma", "Delta")) {
            Files.writeString(root.resolve("src").resolve(name + ".java"),
                    "package app; public class " + name + " {}");
        }
    }

    private static CoverageCensus priorCensus(String generationId) {
        return new CoverageCensus(generationId,
                List.of(new CoverageCensus.ExtractorRow("census-fixture", 4, 4, PluginRunStatus.COMPLETED,
                        CoverageCensus.DOMAIN_MATCHED_NONZERO)),
                2, 4, false, false, Map.of());
    }

    /**
     * Stamps a census + marker onto the ALREADY PERSISTED prior manifest, leaving every other component
     * byte-identical.
     *
     * <p>Written directly rather than produced by the first index run because the run-manifest census
     * is a later task: this cell is about what the REFUSAL does with a prior census that exists, and
     * making it wait on the persist task would leave the fifth construction site unlocked in exactly
     * the window it is most likely to be got wrong.
     */
    private static IndexingManifest stampCensusOnPersistedPrior(Path root) {
        IndexingManifestStore store = new IndexingManifestStore();
        Path file = IndexingCoordinator.manifestPath(root);
        IndexingManifest p = store.load(file).orElseThrow();
        IndexingManifest stamped = new IndexingManifest(p.generationId(), p.artifactCount(), p.kindCounts(),
                p.pluginStatuses(), p.diagnostics(), p.diagnosticSummaries(), p.completedAt(),
                p.rootOriginCounts(), p.profileRoots(), p.linkCount(), p.linkTypeCounts(), p.activePlugins(),
                p.elapsedMillis(), p.graphLinkCount(), p.frameworkSelections(), p.engineIndexSchemaVersion(),
                p.luceneMajorMinor(), p.producerBuild(),
                CoverageCensus.CENSUS_SCHEMA_VERSION, priorCensus(p.generationId()));
        store.save(file, stamped);
        return stamped;
    }

    /**
     * Cell 2 — option (a): the shrink refusal carries the PRIOR generation's census and marker through.
     *
     * <p>The refusal republishes the prior generation — same {@code generationId}, same artifact count,
     * same kind counts, same link counts — and that generation still has a census on disk. Dropping the
     * census here would make {@code manage_project_index action=reindex} report completeness UNKNOWN
     * for the very generation {@code action=inspect} reports with a real ratio.
     */
    @Test
    void theShrinkRefusalRepublishesThePriorCensusAndMarker(@TempDir Path root) throws IOException {
        writeSources(root);
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(), List.of(plugin()));
        coordinator.index(root);
        IndexingManifest prior = stampCensusOnPersistedPrior(root);
        // Touch one file so the run is not a NOOP, leaving the change-set ceiling far below the loss.
        Files.writeString(root.resolve("src").resolve("Alpha.java"),
                "package app; public class Alpha { int x; }");

        IndexingManifest refusal = coordinator.index(root);

        assertThat(refusal.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.SHRINK_REFUSED);
        assertThat(refusal.generationId()).isEqualTo(prior.generationId());
        assertThat(refusal.censusSchemaVersion()).isEqualTo(CoverageCensus.CENSUS_SCHEMA_VERSION);
        assertThat(refusal.coverageCensus()).isEqualTo(prior.coverageCensus());
    }

    /**
     * Cell 3 — {@code action=reindex} and {@code action=inspect} agree about the refusal.
     *
     * <p>MCP renders the object {@code indexProject} returned for {@code reindex} and the reloaded
     * on-disk manifest for {@code inspect}. Two different objects, one generation: if they disagree
     * about completeness the reader has no way to tell which is true.
     */
    @Test
    void reindexAndInspectRenderTheSameVerdictForARefusal(@TempDir Path root) throws IOException {
        writeSources(root);
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(), List.of(plugin()));
        coordinator.index(root);
        stampCensusOnPersistedPrior(root);
        Files.writeString(root.resolve("src").resolve("Alpha.java"),
                "package app; public class Alpha { int x; }");

        IndexingManifest reindexObject = coordinator.index(root);
        IndexingManifest inspectObject = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(root)).orElseThrow();

        CoverageVerdictEvaluator.Verdict reindex = CoverageVerdictEvaluator.evaluate(reindexObject);
        CoverageVerdictEvaluator.Verdict inspect = CoverageVerdictEvaluator.evaluate(inspectObject);

        assertThat(reindexObject.generationId()).isEqualTo(inspectObject.generationId());
        assertThat(reindex.demotesToInvalid()).isEqualTo(inspect.demotesToInvalid());
        assertThat(reindex.completeness()).isEqualTo(inspect.completeness());
        assertThat(reindex.completeness().value()).isEqualTo(Completeness.of(2, 4, false).value());
        assertThat(reindex.diagnostics()).extracting(Diagnostic::code)
                .isEqualTo(inspect.diagnostics().stream().map(Diagnostic::code).toList());
    }

    /**
     * Cell 3, second half — the forbidden shape is asserted ABSENT, explicitly.
     *
     * <p>Marker present with no census would demote a refusal that PROTECTED a good generation: the
     * run refused to publish precisely so the prior generation stays served, and calling it INVALID
     * would punish the guard for working.
     */
    @Test
    void theRefusalNeverStampsAMarkerWithNoCensus(@TempDir Path root) throws IOException {
        writeSources(root);
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(), List.of(plugin()));
        coordinator.index(root);
        // Deliberately NOT stamping a census on the prior: this is the pre-feature/legacy prior, and the
        // refusal must reproduce it as legacy rather than inventing a marker for it.
        Files.writeString(root.resolve("src").resolve("Alpha.java"),
                "package app; public class Alpha { int x; }");

        IndexingManifest refusal = coordinator.index(root);

        assertThat(refusal.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.SHRINK_REFUSED);
        boolean markerWithNoCensus =
                refusal.censusSchemaVersion() != null && refusal.coverageCensus() == null;
        assertThat(markerWithNoCensus).isFalse();
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(refusal);
        assertThat(verdict.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.CENSUS_MISSING);
        assertThat(verdict.demotesToInvalid()).isFalse();
    }
}
