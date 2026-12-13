package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.runtime.index.GenerationPublication.Phase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Pins the pacing contract the feature 438 consumer-layer tests rely on for a deterministic GREEN. */
class PacedNoOpReceiptWriterTest {
    private static final Duration CATCH_UP = Duration.ofSeconds(10);

    @TempDir
    Path root;

    @Test
    void everyCycleIsANoOpThatPreservesGenerationAndServingEpoch() throws Exception {
        try (var fixture = indexed()) {
            var baseline = GenerationPublication.inspect(root);
            try (var writer = new PacedNoOpReceiptWriter(root)) {
                for (int call = 1; call <= 6; call++) {
                    writer.callCompleted();
                    writer.awaitCaughtUp(CATCH_UP);
                    assertThat(writer.transitions()).isEqualTo(call);
                    var state = GenerationPublication.inspect(root);
                    assertThat(state.incomplete()).isFalse();
                    assertThat(state.generation()).isEqualTo(baseline.generation());
                    assertThat(state.servingEpoch()).isEqualTo(baseline.servingEpoch());
                    assertThat(state.checking()).isEqualTo(call % 2 == 1);
                }
            }
        }
    }

    @Test
    void advancesObservedWhileATransitionIsInFlightCoalesceIntoOne() throws Exception {
        try (var fixture = indexed()) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var gate = new AtomicInteger();
            try (var writer = new PacedNoOpReceiptWriter(root, () -> {
                if (gate.getAndIncrement() == 0) {
                    entered.countDown();
                    await(release);
                }
            })) {
                writer.callCompleted();
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                for (int call = 0; call < 49; call++) {
                    writer.callCompleted();
                }
                release.countDown();

                writer.awaitCaughtUp(CATCH_UP);

                assertThat(writer.transitions()).as("one for the first observation, one for the coalesced rest")
                        .isEqualTo(2);
            }
        }
    }

    @Test
    void aWriterDelayedThroughTheFinalBatchStillCatchesUpBeforeProgressIsAsserted() throws Exception {
        try (var fixture = indexed()) {
            var release = new CountDownLatch(1);
            try (var writer = new PacedNoOpReceiptWriter(root, () -> await(release))) {
                for (int call = 0; call < 50; call++) {
                    writer.callCompleted();
                }
                assertThat(writer.transitions()).isZero();
                release.countDown();

                writer.awaitCaughtUp(CATCH_UP);

                assertThat(writer.transitions()).isGreaterThanOrEqualTo(1);
            }
        }
    }

    @Test
    void catchUpFailsWhenTheWriterNeverProgresses() throws Exception {
        try (var fixture = indexed()) {
            var release = new CountDownLatch(1);
            try (var writer = new PacedNoOpReceiptWriter(root, () -> await(release))) {
                writer.callCompleted();
                assertThatThrownBy(() -> writer.awaitCaughtUp(Duration.ofMillis(200)))
                        .isInstanceOf(AssertionError.class).hasMessageContaining("did not catch up");
                release.countDown();
            }
        }
    }

    @Test
    void aWriterFailureIsRethrownToTheTest() throws Exception {
        try (var fixture = indexed()) {
            var writer = new PacedNoOpReceiptWriter(root);
            Files.delete(GenerationPublication.receiptPath(fixture.workspace()));
            writer.callCompleted();

            assertThatThrownBy(() -> writer.awaitCaughtUp(CATCH_UP)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("no longer reusable");
            assertThatThrownBy(writer::close).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void closeLeavesACompleteReusableReceiptEvenMidCheck() throws Exception {
        try (var fixture = indexed()) {
            try (var writer = new PacedNoOpReceiptWriter(root)) {
                writer.callCompleted();
                writer.awaitCaughtUp(CATCH_UP);
                assertThat(GenerationPublication.load(fixture.workspace()).phase()).isEqualTo(Phase.CHECKING);
            }
            assertThat(GenerationPublication.load(fixture.workspace()).phase()).isEqualTo(Phase.COMPLETE);
            assertThat(GenerationPublication.inspect(root).reusable()).isTrue();
        }
    }

    @Test
    void refusesARootWithoutAReusablePublication() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            assertThatThrownBy(() -> new PacedNoOpReceiptWriter(root)).isInstanceOf(IllegalStateException.class);
        }
    }

    private GenerationFixture indexed() throws Exception {
        var fixture = new GenerationFixture(root);
        fixture.coordinator.index(root);
        assertThat(GenerationPublication.inspect(root).reusable()).isTrue();
        return fixture;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("test gate never released");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }
}
