package io.effective.retrieval.core.runtime.service.search;

import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.merged;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 364 — the registry resolution rule and the extension path.
 *
 * <p>Mirrors {@code AppendixPlacementsRegistryTest}, because the two seams make the same promises and
 * a divergence between them would be a surprise for an agent that learned one of them.
 */
class AppendixWindowsRegistryTest {

    @Test
    @DisplayName("the shipped registry contains exactly the two named windows, in a stable order")
    void shippedRegistryHoldsExactlyTheTwoWindows() {
        assertThat(AppendixWindows.all())
                .extracting(AppendixWindow::name)
                .containsExactly("reserved", "additive");
    }

    @Test
    @DisplayName("the default is 'additive' — feature 365 (ROADMAP #243) moved it")
    void defaultIsAdditive() {
        assertThat(AppendixWindows.DEFAULT_NAME).isEqualTo("additive");
        assertThat(AppendixWindows.resolve(null).name()).isEqualTo("additive");
    }

    @Test
    @DisplayName("null, blank, whitespace and unknown all resolve to the default and never throw")
    void unknownNamesResolveToTheDefault() {
        assertThat(AppendixWindows.resolve(null).name()).isEqualTo("additive");
        assertThat(AppendixWindows.resolve("").name()).isEqualTo("additive");
        assertThat(AppendixWindows.resolve("   ").name()).isEqualTo("additive");
        assertThat(AppendixWindows.resolve("aditive").name()).isEqualTo("additive");
        // Feature 365: the case-sensitivity pin had to MOVE to survive the flip. It used to read
        // resolve("ADDITIVE") -> "reserved", which was a real assertion only while the default and the
        // upper-cased name were different windows; with the default now `additive` that line passes
        // whether or not the lookup folds case, and would have been a vacuous guard. `"RESERVED"` is
        // the form a case-insensitive lookup fails: it would resolve to `reserved`, not the default.
        assertThat(AppendixWindows.resolve("RESERVED").name()).isEqualTo("additive");
        assertThat(AppendixWindows.resolve("ADDITIVE").name()).isEqualTo("additive");
    }

    @Test
    @DisplayName("a surrounding-whitespace name still resolves to the window it names")
    void surroundingWhitespaceIsTrimmed() {
        assertThat(AppendixWindows.resolve("  additive  ").name()).isEqualTo("additive");
    }

    @Test
    @DisplayName("the shipped registry is immutable, and the message names the alternative")
    void shippedRegistryRefusesRegistration() {
        assertThatThrownBy(() -> AppendixWindows.shipped().register(new ReservedWindow()))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("AppendixWindows.copyOfDefaults()");
    }

    @Test
    @DisplayName("a duplicate name fails at registration, not at request time")
    void duplicateNameFailsAtRegistration() {
        AppendixWindows registry = AppendixWindows.copyOfDefaults();

        assertThatThrownBy(() -> registry.register(new AdditiveWindow()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already registered: additive");
    }

    @Test
    @DisplayName("a blank window name fails at registration")
    void blankNameFailsAtRegistration() {
        AppendixWindows registry = AppendixWindows.copyOfDefaults();

        assertThatThrownBy(() -> registry.register(new AppendixWindow() {
            @Override
            public String name() {
                return "  ";
            }

            @Override
            public int cut(List<RankedResult> merged, int offset, int maxResults) {
                return offset;
            }
        })).isInstanceOf(IllegalArgumentException.class).hasMessage("window name is required");
    }

    @Test
    @DisplayName("copyOfDefaults returns a COPY — a registration does not leak into the shipped registry")
    void copyOfDefaultsDoesNotLeak() {
        AppendixWindows registry = AppendixWindows.copyOfDefaults();
        registry.register(new AppendixWindow() {
            @Override
            public String name() {
                return "everything";
            }

            @Override
            public int cut(List<RankedResult> merged, int offset, int maxResults) {
                return merged == null ? 0 : merged.size();
            }
        });

        assertThat(registry.get("everything").name()).isEqualTo("everything");
        assertThat(AppendixWindows.resolve("everything").name()).isEqualTo("additive");
        assertThat(AppendixWindows.all()).hasSize(2);
    }

    @Test
    @DisplayName("a test-only window can govern a real cut — the seam is not decoration")
    void aTestOnlyWindowCanGovernACut() {
        AppendixWindows registry = AppendixWindows.copyOfDefaults();
        registry.register(new AppendixWindow() {
            @Override
            public String name() {
                return "everything";
            }

            @Override
            public int cut(List<RankedResult> merged, int offset, int maxResults) {
                return merged.size();
            }
        });
        List<RankedResult> rows = merged("LALAL");

        assertThat(registry.get("everything").cut(rows, 0, 1)).isEqualTo(5);
        assertThat(registry.get("reserved").cut(rows, 0, 1)).isEqualTo(1);
    }
}
