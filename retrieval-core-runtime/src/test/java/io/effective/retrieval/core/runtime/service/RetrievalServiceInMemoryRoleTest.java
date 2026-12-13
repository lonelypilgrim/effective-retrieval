package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ConfigPropertyRoles;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 296: in-memory {@code result(Artifact)} reads {@code fields.role}. */
class RetrievalServiceInMemoryRoleTest {

    @Test
    void inMemoryResultReadsRoleFromArtifactFields() throws Exception {
        RetrievalService service = new RetrievalService();
        Artifact artifact = new Artifact("config.property:GUI_KEY", "config.property", "core", "GUI_KEY",
                "GUI_KEY", "summary", "message key", "messages.properties",
                Map.of("role", ConfigPropertyRoles.MESSAGE_BUNDLE), "properties", "gen", List.of(
                        new Evidence("properties", "messages.properties", null, null, "s", "r",
                                Confidence.HEURISTIC)));

        Method result = RetrievalService.class.getDeclaredMethod("result", Artifact.class, MatchPhase.class,
                double.class, List.class, String.class);
        result.setAccessible(true);
        RankedResult ranked = (RankedResult) result.invoke(service, artifact, MatchPhase.BM25, 0.8,
                List.of("searchableText"), "match");

        assertThat(ranked.role()).isEqualTo(ConfigPropertyRoles.MESSAGE_BUNDLE);
    }
}
