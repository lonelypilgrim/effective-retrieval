package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome.Variant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T051, SC-006) — case-variant ambiguity. */
class ResolveCaseVariantAmbiguityTest {

    @TempDir
    Path projectRoot;

    @Test
    void caseVariantsReturnBothDistinctIds() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.Foo", "Foo", "com.example.Foo"),
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.foo", "foo", "com.example.foo")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Foo", null, null));
        assertThat(outcome.variant()).isEqualTo(Variant.CANDIDATES);
        assertThat(outcome.candidates()).extracting(r -> r.artifactId()).containsExactlyInAnyOrder(
                "java.class:com.example.Foo", "java.class:com.example.foo");
    }
}
