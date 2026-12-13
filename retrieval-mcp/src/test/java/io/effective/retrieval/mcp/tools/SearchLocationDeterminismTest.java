package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 127 (T016): re-index + search an unchanged fixture twice; assert the SERIALIZED JSON payload
 * strings are byte-identical across runs (C7). Uses {@code toPayload} → Jackson JSON string equality
 * to catch key-ordering regressions in {@code location}/{@code kind}/{@code module}/{@code moduleSource}.
 */
class SearchLocationDeterminismTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void reindexAndSearchYieldsByteIdenticalPayloadAcrossRuns() throws Exception {
        // arrange: a multi-artifact fixture with ARTIFACT_RANGE and FILE_ONLY artifacts
        List<Artifact> fixtures = buildFixtures();

        // run 1: fresh index + search + serialize payload
        String run1 = indexAndSearch(fixtures, DetailLevel.FULL);

        // run 2: independent fresh index + search + serialize
        String run2 = indexAndSearch(fixtures, DetailLevel.FULL);

        // assert: byte-identical JSON (not just structural equality — catches key-ordering regressions)
        assertThat(run1)
                .as("serialized full-projection search payload must be byte-identical across re-index runs")
                .isEqualTo(run2);
    }

    @Test
    void conciseProjectionIsAlsoDeterministic() throws Exception {
        List<Artifact> fixtures = buildFixtures();

        String run1 = indexAndSearch(fixtures, DetailLevel.STANDARD);
        String run2 = indexAndSearch(fixtures, DetailLevel.STANDARD);

        assertThat(run1)
                .as("serialized concise-projection search payload must be byte-identical across re-index runs")
                .isEqualTo(run2);
    }

    @Test
    void locationKindModuleModuleSourceAreDeterministic() throws Exception {
        // Focused assertion: the new fields specifically must be stable
        List<Artifact> fixtures = buildFixtures();

        Map<String, Object> payload1 = indexAndSearchAsMap(fixtures, DetailLevel.FULL);
        Map<String, Object> payload2 = indexAndSearchAsMap(fixtures, DetailLevel.FULL);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data1 = (List<Map<String, Object>>) payload1.get("data");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data2 = (List<Map<String, Object>>) payload2.get("data");

        assertThat(data1).hasSameSizeAs(data2);
        for (int i = 0; i < data1.size(); i++) {
            Map<String, Object> e1 = data1.get(i);
            Map<String, Object> e2 = data2.get(i);
            assertThat(e1.get("kind")).isEqualTo(e2.get("kind"));
            assertThat(e1.get("module")).isEqualTo(e2.get("module"));
            assertThat(e1.get("moduleSource")).isEqualTo(e2.get("moduleSource"));
            assertThat(e1.get("location")).isEqualTo(e2.get("location"));
        }
    }

    // ====== helpers ======

    private static String indexAndSearch(List<Artifact> fixtures, DetailLevel projection) throws Exception {
        return MAPPER.writeValueAsString(indexAndSearchAsMap(fixtures, projection));
    }

    private static Map<String, Object> indexAndSearchAsMap(List<Artifact> fixtures, DetailLevel projection) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(fixtures, "gen-determinism-1");
        List<RankedResult> results = search.search("entity", null, null,
                new io.effective.retrieval.core.api.model.RetrievalControls(
                        0.0, 20, 32768, 8, 8, 200, true,
                        java.util.Set.of(), java.util.Set.of()));
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>(
                "gen-determinism-1", results, results.size() + " result(s)",
                List.of(), false, 0, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(results));
        return SearchArtifactsTool.toPayload(response, projection);
    }

    private static List<Artifact> buildFixtures() {
        Evidence rangeEv = new Evidence("prod", "src/domain/PatientEntity.java", 10, 100,
                "snippet", "reason", Confidence.EXACT);
        Artifact rangeArtifact = new Artifact("java.class:com.example.PatientEntity", "java.class", "domain",
                "PatientEntity", "com.example.PatientEntity", "summary",
                "PatientEntity entity class domain",
                "src/domain/PatientEntity.java", Map.of(), "prod", "gen-determinism-1", List.of(rangeEv));

        Evidence fileEv = new Evidence("prod", "config/app.properties", null, null,
                "snippet", "reason", Confidence.HEURISTIC);
        Artifact fileArtifact = new Artifact("config.property:entity.cache.ttl", "config.property", "root",
                "entity.cache.ttl", "entity.cache.ttl", "summary",
                "entity cache ttl configuration property",
                "config/app.properties", Map.of(), "prod", "gen-determinism-1", List.of(fileEv));

        return List.of(rangeArtifact, fileArtifact);
    }
}
