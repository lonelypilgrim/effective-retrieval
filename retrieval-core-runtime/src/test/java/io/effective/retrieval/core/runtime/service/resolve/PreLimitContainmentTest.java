package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T022) — containment survives pre-limit global fan-out. */
class PreLimitContainmentTest {

    @TempDir
    Path projectRoot;

    @Test
    void ownedMemberReturnedDespiteManyGlobalHits() {
        List<io.effective.retrieval.core.api.model.Artifact> artifacts = new ArrayList<>();
        artifacts.add(ResolveSymbolTestFixtures.javaClass("java.class:org.example.Owner",
                "Owner", "org.example.Owner"));
        artifacts.add(ResolveSymbolTestFixtures.javaMethod("java.method:org.example.Owner#target",
                "target", "org.example.Owner#target", "org.example.Owner"));
        for (int i = 0; i < 12; i++) {
            artifacts.add(ResolveSymbolTestFixtures.javaMethod("java.method:org.example.Other" + i + "#target",
                    "target", "org.example.Other" + i + "#target", "org.example.Other" + i));
        }
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, artifacts);
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Owner#target", null, 10));
        assertThat(outcome.unique().artifactId()).isEqualTo("java.method:org.example.Owner#target");
    }
}
