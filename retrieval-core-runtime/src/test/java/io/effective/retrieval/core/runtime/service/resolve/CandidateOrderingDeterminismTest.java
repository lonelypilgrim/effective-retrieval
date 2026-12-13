package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome.Variant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T028) — ordering determinism + limit bounding. */
class CandidateOrderingDeterminismTest {

    @TempDir
    Path projectRoot;

    @Test
    void nullQualifiedNameSortsLastAndLimitReportsOmitted() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                method("java.method:z#m", "m", "z.z#m"),
                method("java.method:a#m", "m", null),
                method("java.method:b#m", "m", "b.b#m")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("m", null, 2));
        assertThat(outcome.variant()).isEqualTo(Variant.CANDIDATES);
        assertThat(outcome.candidates()).extracting(r -> r.artifactId())
                .containsExactly("java.method:b#m", "java.method:z#m");
        assertThat(outcome.omittedCount()).isEqualTo(1);
        assertThat(outcome.truncated()).isTrue();
    }

    private static Artifact method(String id, String name, String qn) {
        Evidence evidence = new Evidence("f", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", name, qn, "s", "t", "F.java:L1",
                Map.of("containingType", "owner"), "f", "gen-resolve-1", List.of(evidence));
    }
}
