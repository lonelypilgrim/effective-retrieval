package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class SpringXmlExtractionResultTest {
    @Test
    void normalizesNullListsToEmptyImmutableLists() {
        SpringXmlExtractionResult result = new SpringXmlExtractionResult(null, null, null);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.injectionLinks()).isEmpty();
        assertThatExceptionOfType(UnsupportedOperationException.class).isThrownBy(() -> result.artifacts().add(null));
        assertThatExceptionOfType(UnsupportedOperationException.class).isThrownBy(() -> result.diagnostics().add(null));
        assertThatExceptionOfType(UnsupportedOperationException.class).isThrownBy(() -> result.injectionLinks().add(null));
    }

    @Test
    void defensivelyCopiesProvidedLists() {
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> injectionLinks = new ArrayList<>();

        SpringXmlExtractionResult result = new SpringXmlExtractionResult(List.of(), diagnostics, injectionLinks);
        diagnostics.add(null);
        injectionLinks.add(null);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.injectionLinks()).isEmpty();
    }

    @Test
    void rejectsNullElementsInProvidedLists() {
        List<Diagnostic> diagnostics = new ArrayList<>();
        diagnostics.add(null);

        assertThatNullPointerException()
                .isThrownBy(() -> new SpringXmlExtractionResult(List.of(), diagnostics, List.of()));
    }

    @Test
    void rejectsNullElementsInInjectionLinksList() {
        List<Link> injectionLinks = new ArrayList<>();
        injectionLinks.add(null);

        assertThatNullPointerException()
                .isThrownBy(() -> new SpringXmlExtractionResult(List.of(), List.of(), injectionLinks));
    }
}
