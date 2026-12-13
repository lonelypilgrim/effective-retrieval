package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (diff-gate Optional 1, FR-009) — every {@code index.coverage_empty_extractor} observation
 * survives on the async MCP path, as it already does on the other two serve-time constructions.
 *
 * <p>{@code index.coverage_empty_extractor} is emitted ONE PER EXTRACTOR (FR-009), so a roster with two
 * empty extractors legitimately produces two diagnostics carrying the same code and different
 * {@code pluginId} details. {@code McpRetrievalFacade.withOnDiskCoverage} suppressed duplicates BY CODE
 * — against the accumulating list, so the second row was compared with the first row it had just added
 * — and collapsed the roster to one. {@code RetrievalService.status()} and
 * {@code ManifestStatusReader.manifestDerived} both keep all of them, so the same generation described
 * one plugin on one surface and two on the others.
 *
 * <h2>Why the dedupe cannot simply be deleted</h2>
 *
 * <p>It is load-bearing on this path and only this one: an async job's persisted state carries the
 * diagnostics {@code indexProject} returned, and those ALREADY include the coverage overlay
 * ({@code RetrievalService.java:441-448} → {@code McpRetrievalFacade.runIndex}). Re-evaluating the
 * manifest here would otherwise publish every coverage diagnostic twice. The identity of an observation
 * is therefore its code AND its subject — the {@code pluginId} the row is about — never the code alone.
 */
class CoverageEmptyExtractorSurfaceParityTest {

    private static final String PRODUCING = "coverage-producing";
    private static final String EMPTY_ONE = "coverage-empty-one";
    private static final String EMPTY_TWO = "coverage-empty-two";

    /**
     * One producing extractor plus two whose declared {@code *.java} domain matches every file while
     * their effective read scope is a directory that does not exist — the measured Liferay shape, twice.
     * The generation stays FRESH (artifacts exist), so nothing here rides a demotion.
     */
    private static RetrievalRuntimeFactory factory() {
        return RetrievalRuntimeFactory.withPlugins(List.of(
                CoverageFixtures.readingFrom(PRODUCING, List.of("*.java"), "src"),
                CoverageFixtures.readingFrom(EMPTY_ONE, List.of("*.java"), "no-such-dir-one"),
                CoverageFixtures.readingFrom(EMPTY_TWO, List.of("*.java"), "no-such-dir-two")));
    }

    /**
     * The reproducing shape is a {@code REUSED} submit — {@code index_project} called again inside the
     * freshness TTL.
     *
     * <p>Locating it is the point. When the same call ran the index, the async job state already carries
     * the roster the overlay re-derives, so the by-code suppression drops the RE-DERIVED copies and the
     * originals survive: the two surfaces agree by accident. {@code AsyncIndexingCoordinator.submit}
     * builds its {@code REUSED} record with {@code List.of()} diagnostics
     * ({@code AsyncIndexingCoordinator.java:98}), so on that path the overlay is the only source of the
     * roster — and the by-code test runs against the ACCUMULATING list, comparing the roster's second
     * row with the first row it has just added and dropping it.
     */
    @Test
    void aReusedSubmitKeepsEveryEmptyExtractorRowTheServiceKeeps(@TempDir Path projectRoot)
            throws Exception {
        CoverageFixtures.writeJava(projectRoot, "src/app/Alpha.java");
        Path root = projectRoot.toAbsolutePath().normalize();

        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(factory());
        facade.indexProject(root);
        awaitTerminal(facade, root);
        RetrievalStatus reused = facade.indexProject(root, false, 3600);

        // The reference: the same persisted generation read by RetrievalService.status(), the
        // construction that has never deduped. Read from a SEPARATE service so neither figure is a copy
        // of the other.
        RetrievalStatus service = factory().create(root).status();

        assertThat(reused.state())
                .as("precondition: this submit really did take the REUSED branch, whose record carries "
                        + "no diagnostics of its own")
                .isEqualTo("REUSED");
        assertThat(emptyExtractorPlugins(service))
                .as("precondition: this roster really does produce two empty-extractor rows")
                .containsExactlyInAnyOrder(EMPTY_ONE, EMPTY_TWO);
        assertThat(emptyExtractorPlugins(reused))
                .as("the async MCP surface must describe the same roster")
                .containsExactlyInAnyOrderElementsOf(emptyExtractorPlugins(service));
    }

    @Test
    void theAsyncPathStillPublishesEachCoverageDiagnosticOnlyOnce(@TempDir Path projectRoot)
            throws Exception {
        // The control the dedupe exists for. The async job state already carries the coverage overlay
        // indexProject returned, so a fix that simply dropped the suppression would publish every
        // coverage diagnostic twice — passing the cell above while doubling the payload.
        CoverageFixtures.writeJava(projectRoot, "src/app/Alpha.java");
        Path root = projectRoot.toAbsolutePath().normalize();

        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(factory());
        facade.indexProject(root);
        RetrievalStatus async = awaitTerminal(facade, root);

        List<String> plugins = emptyExtractorPlugins(async);
        assertThat(plugins).doesNotHaveDuplicates();
    }

    private static RetrievalStatus awaitTerminal(McpRetrievalFacade facade, Path root)
            throws InterruptedException {
        RetrievalStatus latest = null;
        for (int attempt = 0; attempt < 200; attempt++) {
            latest = facade.indexStatus(root);
            if ("SUCCEEDED".equals(latest.state()) || "REUSED".equals(latest.state())) {
                return latest;
            }
            Thread.sleep(50);
        }
        return latest;
    }

    private static List<String> emptyExtractorPlugins(RetrievalStatus status) {
        return status.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.COVERAGE_EMPTY_EXTRACTOR.equals(d.code()))
                .map(CoverageEmptyExtractorSurfaceParityTest::pluginId)
                .toList();
    }

    private static String pluginId(Diagnostic diagnostic) {
        Object value = diagnostic.details() == null ? null
                : diagnostic.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID);
        return String.valueOf(value);
    }
}
