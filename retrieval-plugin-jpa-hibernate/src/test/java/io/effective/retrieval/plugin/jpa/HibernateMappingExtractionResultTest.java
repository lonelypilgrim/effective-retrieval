package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class HibernateMappingExtractionResultTest {
    @Test
    void normalizesNullListsToEmptyImmutableLists() {
        HibernateMappingExtractionResult result = new HibernateMappingExtractionResult(null, null);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
        assertThatExceptionOfType(UnsupportedOperationException.class).isThrownBy(() -> result.artifacts().add(null));
        assertThatExceptionOfType(UnsupportedOperationException.class).isThrownBy(() -> result.diagnostics().add(null));
    }

    @Test
    void defensivelyCopiesProvidedLists() {
        List<Diagnostic> diagnostics = new ArrayList<>();

        HibernateMappingExtractionResult result = new HibernateMappingExtractionResult(List.of(), diagnostics);
        diagnostics.add(null);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void rejectsNullElementsInProvidedLists() {
        List<Diagnostic> diagnostics = new ArrayList<>();
        diagnostics.add(null);

        assertThatNullPointerException()
                .isThrownBy(() -> new HibernateMappingExtractionResult(List.of(), diagnostics));
    }
}
