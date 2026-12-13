package io.effective.retrieval.core.runtime.index;

import static io.effective.retrieval.core.runtime.index.GenerationFixture.A;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 442 (FR-001, FR-002, FR-007): the generation a {@code RetrievalService} last SERVED.
 *
 * <p>It is written in exactly two places:
 * <ul>
 *   <li>(a) an outer verified read that returned normally, which writes the verified generation;
 *   <li>(b) a standalone successful load, which writes the loaded generation.
 * </ul>
 * Nothing else writes it: not a load inside an in-flight verified read, not a read that throws, and not
 * a rejected publication. {@code release()} clears it. The trace reads it on every call, so the
 * accessor must never block; the monitor test pins that.
 */
class RetrievalServiceServedGenerationTest {
    @TempDir
    Path root;

    private static String read(GenerationFixture fixture) {
        return fixture.service.readVerified(() -> fixture.service.getArtifact(A).orElseThrow().id());
    }

    /** Publishes a NEW generation through a separate writer, as an external {@code er index} would. */
    private static String publishExternally(Path root, String field) throws Exception {
        try (var writer = new GenerationFixture(root)) {
            writer.editAlpha(field);
            return writer.coordinator.index(root).generationId();
        }
    }

    @Test
    void aVerifiedReadRecordsItsGenerationAndTheNextPublicationMovesIt() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            String first = fixture.coordinator.index(root).generationId();
            assertThat(fixture.service.servedGenerationId()).as("indexing alone serves nothing").isNull();

            assertThat(read(fixture)).isEqualTo(A);
            assertThat(fixture.service.servedGenerationId()).isEqualTo(first);

            String second = publishExternally(root, "secondAlpha");
            assertThat(second).as("sabotage applied: a different generation was published").isNotEqualTo(first);
            assertThat(fixture.service.servedGenerationId())
                    .as("a publication nobody has been served from does not move the label").isEqualTo(first);

            assertThat(read(fixture)).isEqualTo(A);
            assertThat(fixture.service.servedGenerationId()).isEqualTo(second);
        }
    }

    @Test
    void aRebindFollowedByAThrowingOperationRecordsNothing() throws Exception {
        String generation;
        try (var writer = new GenerationFixture(root)) {
            generation = writer.coordinator.index(root).generationId();
        }
        try (var restarted = new GenerationFixture(root)) {
            assertThat(restarted.search.currentGenerationId()).as("cold: nothing is loaded yet").isEmpty();

            assertThatThrownBy(() -> restarted.service.readVerified(() -> {
                throw new IllegalStateException("operation failed after the bind");
            })).isInstanceOf(IllegalStateException.class);

            assertThat(restarted.search.currentGenerationId())
                    .as("sabotage applied: the verified read rebound (loaded) the generation before failing")
                    .contains(generation);
            assertThat(restarted.service.servedGenerationId())
                    .as("a load inside an in-flight verified read is not a commit; the read failed").isNull();
        }
    }

    @Test
    void aThrowingReadAfterANewPublicationKeepsThePriorGeneration() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            String first = fixture.coordinator.index(root).generationId();
            read(fixture);
            String second = publishExternally(root, "secondAlpha");
            assertThat(second).isNotEqualTo(first);

            assertThatThrownBy(() -> fixture.service.readVerified(() -> {
                throw new IllegalStateException("operation failed");
            })).isInstanceOf(IllegalStateException.class);

            assertThat(fixture.service.servedGenerationId())
                    .as("the label is written only after a read returns normally").isEqualTo(first);
        }
    }

    @Test
    void aReceiptThatChangesMidReadRejectsTheReadAndRecordsNothing() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            String first = fixture.coordinator.index(root).generationId();
            read(fixture);

            assertThatThrownBy(() -> fixture.service.readVerified(() -> {
                GenerationPublication.begin(fixture.workspace(), "mid-read-target", first);
                return fixture.service.getArtifact(A).orElseThrow().id();
            })).isInstanceOf(IndexAttemptFailure.class);

            assertThat(GenerationPublication.writeUncertain(root))
                    .as("sabotage applied: the receipt went PENDING inside the operation").isTrue();
            assertThat(fixture.service.servedGenerationId()).isEqualTo(first);
        }
    }

    @Test
    void anIncompletePublicationIsRejectedBeforeTheReadAndRecordsNothing() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            String first = fixture.coordinator.index(root).generationId();
            read(fixture);
            GenerationPublication.begin(fixture.workspace(), "pending-target", first);
            assertThat(GenerationPublication.inspect(root).incomplete()).as("sabotage applied").isTrue();

            assertThatThrownBy(() -> read(fixture)).isInstanceOf(IndexAttemptFailure.class);

            assertThat(fixture.service.servedGenerationId()).isEqualTo(first);
        }
    }

    @Test
    void aStandaloneLoadRecordsTheLoadedGenerationAndReleaseClearsIt() throws Exception {
        String generation;
        try (var writer = new GenerationFixture(root)) {
            generation = writer.coordinator.index(root).generationId();
        }
        try (var restarted = new GenerationFixture(root)) {
            assertThat(restarted.service.loadStoredIndex(root).freshness()).isEqualTo("FRESH");
            assertThat(restarted.service.servedGenerationId()).isEqualTo(generation);

            restarted.service.release();

            assertThat(restarted.service.servedGenerationId()).as("a released service serves nothing").isNull();
        }
    }

    @Test
    void aFailedLoadRecordsNothing() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            assertThat(fixture.service.loadStoredIndex(root).freshness())
                    .as("sabotage applied: nothing is indexed, so the load fails").isNotEqualTo("FRESH");
            assertThat(fixture.service.servedGenerationId()).isNull();
        }
    }

    @Test
    void theAccessorNeverWaitsForTheServiceMonitor() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            fixture.coordinator.index(root);
            read(fixture);
            CountDownLatch held = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Thread holder = new Thread(() -> {
                synchronized (fixture.service) {
                    held.countDown();
                    try {
                        release.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
            });
            holder.start();
            try {
                assertThat(held.await(5, TimeUnit.SECONDS)).as("sabotage applied: the monitor is held").isTrue();
                long started = System.nanoTime();
                String served = fixture.service.servedGenerationId();
                long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

                assertThat(served).isNotNull();
                assertThat(elapsedMillis).as("the trace path must not wait on the service lock").isLessThan(100L);
            } finally {
                release.countDown();
                holder.join(5_000);
            }
        }
    }
}
