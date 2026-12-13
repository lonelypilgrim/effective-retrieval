package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T017, FR-003a) — type survives with constructor sibling. */
class TypeRepresentingRetentionTest {

    @TempDir
    Path projectRoot;

    @Test
    void typeRepresentingOwnerSurvivesStep4aWithConstructorTwin() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.T", "T", "com.example.T"),
                ResolveSymbolTestFixtures.javaConstructor("java.constructor:com.example.T#<init>",
                        "<init>", "com.example.T")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("T", null, null));
        assertThat(outcome.unique().artifactId()).isEqualTo("java.class:com.example.T");
    }
}
