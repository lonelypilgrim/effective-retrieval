package io.effective.retrieval.tests.chain;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * Feature 060 US3 (C2 fix) — {@code explain_flow} step records carry an
 * {@code accessMode} field derived from the underlying link type
 * ({@code reads} → {@code "read"}, {@code writes} → {@code "write"},
 * {@code null} on every other hop). The engine NEVER overwrites two distinct
 * steps to {@code "both"} (data-model R2; Round 1 F15).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FlowExplanationAccessModeTest {

    private Path projectRoot;
    private ChainFixtureLoader.Loaded loaded;

    @BeforeAll
    void indexFixture() throws IOException {
        projectRoot = Files.createTempDirectory("060-chain-c2-");
        loaded = ChainFixtureLoader.loadInto(projectRoot);
    }

    @AfterAll
    void cleanup() throws IOException {
        if (projectRoot == null) return;
        Files.walkFileTree(projectRoot, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    @Test
    void dataStoresReachedSurfacesTheChainTableEvenWhenPaginatedOffThePage() {
        // Feature 072 — constrain maxResults=2 so the deep table hop is paginated OFF the steps
        // page; dataStoresReached (computed from the FULL accepted traversal) MUST still surface
        // db.table:DOCUMENT, with access mode "both" (the chain has a SELECT read + an UPDATE write).
        io.effective.retrieval.core.api.model.RetrievalControls controls =
                new io.effective.retrieval.core.api.model.RetrievalControls(
                        0.0, 2, 32768, 8, 8, 200, true, java.util.Set.of(), java.util.Set.of());
        FlowExplanationResult result = loaded.service().explainFlow(new FlowExplanationQuery(
                loaded.constants().strutsActionWorkspace(), controls, null));

        assertThat(result.steps()).hasSize(2);
        assertThat(result.steps()).extracting(FlowStep::artifactId)
                .doesNotContain(loaded.constants().tableDocument());
        io.effective.retrieval.core.api.model.FlowDataStore table = result.dataStoresReached().stream()
                .filter(ds -> loaded.constants().tableDocument().equals(ds.artifactId()))
                .findFirst().orElseThrow();
        assertThat(table.kind()).isEqualTo("db.table");
        assertThat(table.accessMode()).isEqualTo("both");
    }

    @Test
    void readsLinkStepsCarryReadAccessModeAndNonDataStoreStepsCarryNull() {
        FlowExplanationResult result = loaded.service().explainFlow(
                new FlowExplanationQuery(loaded.constants().strutsActionWorkspace()));

        List<FlowStep> steps = result.steps();
        assertThat(steps).isNotEmpty();

        for (FlowStep step : steps) {
            String linkType = step.linkType();
            switch (linkType) {
                case "reads" -> assertThat(step.accessMode())
                        .as("accessMode for reads step %s", step.linkId()).isEqualTo("read");
                case "writes" -> assertThat(step.accessMode())
                        .as("accessMode for writes step %s", step.linkId()).isEqualTo("write");
                default -> assertThat(step.accessMode())
                        .as("accessMode for %s step %s MUST be null per data-model R2",
                                linkType, step.linkId()).isNull();
            }
        }
    }

    @Test
    void readAndWriteToSameTargetKeepIndividualAccessModesNeverOverwrittenToBoth() {
        // Round 1 F15: when two distinct steps reach the same (source, target)
        // pair — one via "reads", one via "writes" — each step keeps its OWN
        // accessMode. The engine MUST NOT collapse both to "both".
        FlowExplanationResult result = loaded.service().explainFlow(
                new FlowExplanationQuery(loaded.constants().strutsActionWorkspace()));

        List<FlowStep> stepsToDocument = result.steps().stream()
                .filter(s -> loaded.constants().tableDocument().equals(s.artifactId()))
                .toList();
        // Round 2 F2 (post-impl test-quality review): pin that the chain actually
        // reaches the table — otherwise a regression that dropped the data-store
        // hop entirely would silently satisfy the "no 'both'" guard below by
        // operating on an empty list.
        assertThat(stepsToDocument)
                .as("chain should reach db.table:DOCUMENT via reads + writes hops")
                .isNotEmpty();
        // Each step's accessMode is "read" or "write" (per its own link type) —
        // the engine MUST NOT overwrite either step to "both" (data-model R2).
        assertThat(stepsToDocument)
                .extracting(FlowStep::accessMode)
                .containsAnyOf("read", "write")
                .doesNotContain("both");
    }
}
