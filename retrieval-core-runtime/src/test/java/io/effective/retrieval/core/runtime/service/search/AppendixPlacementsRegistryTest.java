package io.effective.retrieval.core.runtime.service.search;

import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.appendix;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.ids;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.lexical;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.RankedResult;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 310 (T011) — the registry contract R1-R5, and SC-009: a strategy defined ONLY in test
 * sources governs the served order with zero production lines changed.
 *
 * <p>{@link #aTestOnlyStrategyGovernsTheServedOrder()} is the whole justification for FR-016b. If
 * this test needed an edit to {@code AppendixPlacements}, {@code RetrievalService}, or either
 * shipped strategy, the seam would be decoration rather than an extension point.
 */
class AppendixPlacementsRegistryTest {

    /** Defined here, in test sources. Nothing in production knows this class exists. */
    private static final class AppendixFirstPlacement implements AppendixPlacementStrategy {
        @Override
        public String name() {
            return "test-appendix-first";
        }

        @Override
        public List<RankedResult> place(List<RankedResult> lexical, List<RankedResult> appendix,
                int maxResults) {
            List<RankedResult> merged = new ArrayList<>();
            if (appendix != null) {
                merged.addAll(appendix);
            }
            if (lexical != null) {
                merged.addAll(lexical);
            }
            List<RankedResult> reAnchored = new ArrayList<>(merged.size());
            for (int i = 0; i < merged.size(); i++) {
                reAnchored.add(merged.get(i).withRank(i + 1));
            }
            return reAnchored;
        }
    }

    // ------------------------------------------------------------------ R1, R2: default resolution

    @Test
    void nullResolvesToTheDefault() {
        assertThat(AppendixPlacements.resolve(null).name()).isEqualTo("reserved-budget");
    }

    @Test
    void blankResolvesToTheDefault() {
        assertThat(AppendixPlacements.resolve("").name()).isEqualTo("reserved-budget");
        assertThat(AppendixPlacements.resolve("   ").name()).isEqualTo("reserved-budget");
    }

    @Test
    void unknownNameResolvesToTheDefaultAndNeverThrows() {
        assertThat(AppendixPlacements.resolve("no-such-strategy").name())
                .isEqualTo("reserved-budget");
    }

    // ------------------------------------------------------------------ R3: named resolution

    @Test
    void shippedStrategiesResolveByName() {
        assertThat(AppendixPlacements.resolve("trailing")).isInstanceOf(TrailingPlacement.class);
        assertThat(AppendixPlacements.resolve("reserved-budget"))
                .isInstanceOf(ReservedBudgetPlacement.class);
    }

    // ------------------------------------------------------------------ R4 / SC-009

    @Test
    void aTestOnlyStrategyGovernsTheServedOrder() {
        AppendixPlacements registry = AppendixPlacements.copyOfDefaults();
        registry.register(new AppendixFirstPlacement());

        AppendixPlacementStrategy resolved = registry.get("test-appendix-first");
        List<RankedResult> placed = resolved.place(lexical(3), appendix(2, 3), 20);

        assertThat(resolved.name()).isEqualTo("test-appendix-first");
        assertThat(ids(placed)).containsExactly("A1", "A2", "L1", "L2", "L3");
        // and it inherits the shipped strategies rather than replacing them
        assertThat(registry.get("trailing")).isInstanceOf(TrailingPlacement.class);
    }

    @Test
    void theShippedRegistryRejectsRegistration() {
        // The hazard: `shipped()` is what production resolves against. If a caller could register
        // into it, one test's strategy would leak into every later request in the JVM. The failure
        // names the alternative rather than just refusing.
        assertThatThrownBy(() -> AppendixPlacements.shipped().register(new AppendixFirstPlacement()))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("copyOfDefaults");

        assertThat(AppendixPlacements.shipped().get("test-appendix-first").name())
                .as("the failed registration must not have taken effect")
                .isEqualTo("reserved-budget");
    }

    // ------------------------------------------------------------------ R5: duplicate registration

    @Test
    void duplicateRegistrationFailsFast() {
        AppendixPlacements registry = AppendixPlacements.copyOfDefaults();

        assertThatThrownBy(() -> registry.register(new TrailingPlacement()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("trailing");
    }
}
