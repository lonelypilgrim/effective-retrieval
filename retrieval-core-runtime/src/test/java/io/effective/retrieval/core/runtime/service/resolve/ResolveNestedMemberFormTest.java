package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T021, FR-004) — nested shorthand Outer.Inner#method via suffix path. */
class ResolveNestedMemberFormTest {

    @TempDir
    Path projectRoot;

    @Test
    void shorthandTypePartResolvesViaSuffixNotExactFqnTerm() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.Outer.Inner",
                        "Inner", "com.example.Outer.Inner"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.example.Outer.Inner#run",
                        "run", "com.example.Outer.Inner#run", "com.example.Outer.Inner")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Outer.Inner#run", null, null));
        assertThat(outcome.unique().artifactId()).isEqualTo("java.method:com.example.Outer.Inner#run");
    }
}
