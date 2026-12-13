package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome.Variant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T025, SC-003) — multi-type bare name ambiguity. */
class ResolveAmbiguityMultiTypeTest {

    @TempDir
    Path projectRoot;

    @Test
    void bareSaveReturnsThreeCandidatesNeverUnique() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                method("java.method:a.A#save", "a.A"),
                method("java.method:b.B#save", "b.B"),
                method("java.method:c.C#save", "c.C")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("save", null, null));
        assertThat(outcome.variant()).isEqualTo(Variant.CANDIDATES);
        assertThat(outcome.candidates()).hasSize(3);
        assertThat(outcome.candidates()).allMatch(r -> r.matchedAttributes().stream()
                .anyMatch(a -> "containingType".equals(a.key())));
    }

    private static io.effective.retrieval.core.api.model.Artifact method(String id, String owner) {
        return ResolveSymbolTestFixtures.javaMethod(id, "save", owner + "#save", owner);
    }
}
