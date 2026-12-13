package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.ResolveTestSeams;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T023) — internal scan cap applied after containment. */
class CandidateScanCapContainmentTest {

    @TempDir
    Path projectRoot;

    @Test
    void ownedMatchSurvivesLoweredInternalCap() {
        List<io.effective.retrieval.core.api.model.Artifact> artifacts = new ArrayList<>();
        artifacts.add(ResolveSymbolTestFixtures.javaClass("java.class:org.example.Owner",
                "Owner", "org.example.Owner"));
        artifacts.add(ResolveSymbolTestFixtures.javaMethod("java.method:org.example.Owner#needle",
                "needle", "org.example.Owner#needle", "org.example.Owner"));
        for (int i = 0; i < 8; i++) {
            artifacts.add(ResolveSymbolTestFixtures.javaMethod("java.method:org.example.X" + i + "#needle",
                    "needle", "org.example.X" + i + "#needle", "org.example.X" + i));
        }
        // Feature 357: the cap is set on THIS service instance, not on a process-global that every
        // other test class in this JVM would also have been reading while it was lowered.
        RetrievalService service = ResolveTestSeams.withCandidateScanCap(
                ResolveSymbolTestFixtures.service(projectRoot, artifacts), 5);
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Owner#needle", null, 10));
        assertThat(outcome.unique().artifactId()).isEqualTo("java.method:org.example.Owner#needle");
    }
}
