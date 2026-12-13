package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome.Variant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T026) — overload ambiguity. */
class ResolveOverloadTest {

    @TempDir
    Path projectRoot;

    @Test
    void sameMemberNameDifferentSignaturesAreCandidates() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.T", "T", "com.example.T"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.example.T#method(int)",
                        "method", "com.example.T#method(int)", "com.example.T"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.example.T#method(String)",
                        "method", "com.example.T#method(String)", "com.example.T")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("T#method", null, null));
        assertThat(outcome.variant()).isEqualTo(Variant.CANDIDATES);
        assertThat(outcome.candidates()).extracting(r -> r.artifactId()).containsExactlyInAnyOrder(
                "java.method:com.example.T#method(int)", "java.method:com.example.T#method(String)");
    }
}
