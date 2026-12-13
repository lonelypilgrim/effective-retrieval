package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome.Variant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T027) — no match diagnostic. */
class ResolveNoMatchTest {

    @TempDir
    Path projectRoot;

    @Test
    void unknownNameReturnsNoneWithNoMatch() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot,
                List.of(ResolveSymbolTestFixtures.javaClass("java.class:a.A", "A", "a.A")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("NoSuchThing", null, null));
        assertThat(outcome.variant()).isEqualTo(Variant.NONE);
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .contains(ResolveDiagnosticCodes.NO_MATCH);
        assertThat(outcome.generationId()).isEqualTo("gen-resolve-1");
    }
}
