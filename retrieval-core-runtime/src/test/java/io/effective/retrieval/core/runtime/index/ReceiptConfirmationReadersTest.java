package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static io.effective.retrieval.core.runtime.index.GenerationFixture.A;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 438, consumer layers. Every consumer reaches the publication verdict only through the static
 * {@code inspect}, so the no-op transitions are produced by a {@link PacedNoOpReceiptWriter} that runs
 * concurrently and is paced by completed OUTER calls: at most two receipt changes can land inside any
 * one call, which the inspection's confirmation budget absorbs — GREEN is deterministic. Before the fix
 * any change landing between one inspection's reads produced a false verdict, so RED is a counted,
 * recorded non-zero number of false verdicts over the fixed call count.
 */
class ReceiptConfirmationReadersTest {
    private static final int BATCH = 50;
    private static final Duration CATCH_UP = Duration.ofSeconds(30);

    @TempDir
    Path root;

    @Test
    void statusStaysFreshOnTheUnchangedGenerationWhileANoOpCheckRuns() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            String generation = fixture.coordinator.index(root).generationId();
            RetrievalStatus baseline = fixture.service.status();
            assertThat(baseline.freshness()).isEqualTo("FRESH");

            List<String> falseVerdicts = paced(2_000, () -> {
                RetrievalStatus status = fixture.service.status();
                return "FRESH".equals(status.freshness()) && generation.equals(status.artifactGenerationId())
                        ? null : status.freshness() + " " + status.artifactGenerationId();
            });

            assertThat(falseVerdicts).as("status calls reporting an unchanged generation as not FRESH").isEmpty();
        }
    }

    @Test
    void verifiedReadsKeepServingTheLastGenerationWhileANoOpCheckRuns() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            fixture.coordinator.index(root);
            assertThat(fixture.service.loadStoredIndex(root).freshness()).isEqualTo("FRESH");

            List<String> falseVerdicts = paced(2_000, () -> {
                try {
                    var artifact = fixture.service.readVerified(() -> fixture.service.getArtifact(A).orElseThrow());
                    return A.equals(artifact.id()) ? null : "served " + artifact.id();
                } catch (RuntimeException readFailure) {
                    return readFailure.getClass().getSimpleName() + ": " + readFailure.getMessage();
                }
            });

            assertThat(falseVerdicts).as("verified reads refused for an unchanged generation").isEmpty();
        }
    }

    @Test
    void coldStoredLoadsLoadTheUnchangedGenerationWhileANoOpCheckRuns() throws Exception {
        String generation;
        try (var writer = new GenerationFixture(root)) {
            generation = writer.coordinator.index(root).generationId();
        }

        List<String> falseVerdicts = paced(500, () -> {
            try (var restarted = new GenerationFixture(root)) {
                RetrievalStatus loaded = restarted.service.loadStoredIndex(root);
                return "FRESH".equals(loaded.freshness()) && generation.equals(loaded.artifactGenerationId())
                        ? null : loaded.freshness() + " " + loaded.artifactGenerationId();
            }
        });

        assertThat(falseVerdicts).as("cold loads reporting an unchanged generation as unavailable").isEmpty();
    }

    /**
     * Runs {@code calls} outer calls under a paced no-op writer, catching up between batches and after the
     * last one, and returns every false verdict (a non-null description). Asserts the writer really ran.
     */
    private List<String> paced(int calls, Callable<String> call) throws Exception {
        List<String> falseVerdicts = new ArrayList<>();
        try (var writer = new PacedNoOpReceiptWriter(root)) {
            for (int i = 1; i <= calls; i++) {
                String falseVerdict = call.call();
                if (falseVerdict != null) {
                    falseVerdicts.add("call " + i + ": " + falseVerdict);
                }
                writer.callCompleted();
                if (i % BATCH == 0) {
                    writer.awaitCaughtUp(CATCH_UP);
                }
            }
            writer.awaitCaughtUp(CATCH_UP);
            assertThat(writer.transitions()).as("writer progress").isGreaterThanOrEqualTo(calls / BATCH);
        }
        return falseVerdicts;
    }
}
