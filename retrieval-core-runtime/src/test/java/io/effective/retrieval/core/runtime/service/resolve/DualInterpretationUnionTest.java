package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome.Variant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T050) — dual-interpretation union. */
class DualInterpretationUnionTest {

    @TempDir
    Path projectRoot;

    @Test
    void constantCaseUnionsTypeAndMemberHitsWithoutCrossDropping() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.SAVE_DATA",
                        "SAVE_DATA", "com.example.SAVE_DATA"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.example.Owner#SAVE_DATA",
                        "SAVE_DATA", "com.example.Owner#SAVE_DATA", "com.example.Owner")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("SAVE_DATA", null, null));
        assertThat(outcome.variant()).isEqualTo(Variant.CANDIDATES);
        assertThat(outcome.candidates()).extracting(r -> r.artifactId()).contains(
                "java.class:com.example.SAVE_DATA", "java.method:com.example.Owner#SAVE_DATA");
    }
}
