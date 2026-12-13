package io.effective.retrieval.tests.output;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContentMatchEvidence;
import io.effective.retrieval.core.api.model.ContentMatchRole;
import io.effective.retrieval.core.api.model.ContentSourceStatus;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Feature 148: content source status is emitted and remains lossless under dataDefaults compaction. */
class LiquibaseGeneratedStatusPayloadTest {
    private static final String SNAPSHOT = "db/changelog.xml";

    @Test
    @SuppressWarnings("unchecked")
    void homogeneousSourceStatusPageHoistsStatusButNotRank() {
        List<RankedResult> results = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            results.add(changeset("generated" + i, i, ContentMatchRole.REFERENCES, ContentSourceStatus.GENERATED));
        }

        Map<String, Object> compacted = compact(results);

        Map<String, Object> dataDefaults = (Map<String, Object>) compacted.get("dataDefaults");
        assertThat(dataDefaults).containsEntry("contentSourceStatus", "GENERATED");
        assertThat(dataDefaults).doesNotContainKey("rank");

        List<Map<String, Object>> records = (List<Map<String, Object>>) compacted.get("data");
        assertThat(records).hasSize(10);
        for (Map<String, Object> record : records) {
            assertThat(record).doesNotContainKey("contentSourceStatus");
            Map<String, Object> reconstructed = new LinkedHashMap<>(dataDefaults);
            reconstructed.putAll(record);
            assertThat(reconstructed.get("contentSourceStatus")).isEqualTo("GENERATED");
            assertThat(reconstructed.get("rank")).isNotNull();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void mixedSourceStatusPageKeepsStatusPerRecord() {
        List<RankedResult> results = List.of(
                changeset("primary", 1, ContentMatchRole.DEFINES, ContentSourceStatus.PRIMARY),
                changeset("generated", 2, ContentMatchRole.DEFINES, ContentSourceStatus.GENERATED));

        Map<String, Object> compacted = compact(results);

        Map<String, Object> dataDefaults =
                (Map<String, Object>) compacted.getOrDefault("dataDefaults", Map.of());
        assertThat(dataDefaults).doesNotContainKey("contentSourceStatus");
        List<Map<String, Object>> records = (List<Map<String, Object>>) compacted.get("data");
        assertThat(records.get(0)).containsEntry("contentSourceStatus", "PRIMARY");
        assertThat(records.get(1)).containsEntry("contentSourceStatus", "GENERATED");
    }

    @Test
    @SuppressWarnings("unchecked")
    void nonContentJavaResultOmitsSourceStatusKey() {
        RankedResult exact = new RankedResult("java.class:Widget", "java.class:Widget", "Widget",
                "com.example.Widget", MatchPhase.EXACT, 1, 1.0, List.of("name"), "src/Widget.java:L1",
                true, "exact", Confidence.EXACT, List.of(), "java.class", "root",
                ModuleSource.DEFAULTED, null, null);

        Map<String, Object> compacted = compact(List.of(exact));

        List<Map<String, Object>> records = (List<Map<String, Object>>) compacted.get("data");
        assertThat(records.getFirst()).doesNotContainKey("contentSourceStatus");
        Map<String, Object> dataDefaults =
                (Map<String, Object>) compacted.getOrDefault("dataDefaults", Map.of());
        assertThat(dataDefaults).doesNotContainKey("contentSourceStatus");
    }

    private static RankedResult changeset(
            String idSuffix,
            int rank,
            ContentMatchRole role,
            ContentSourceStatus sourceStatus
    ) {
        String id = "liquibase.changeset:" + idSuffix;
        SourceLocation loc = new SourceLocation(SNAPSHOT, 100 + rank, 100 + rank,
                RangePrecision.DECLARATION_LINE, CoordinateSource.PRIMARY_EVIDENCE);
        ContentMatchEvidence contentMatch =
                new ContentMatchEvidence(role, "concept_class", sourceStatus);
        return new RankedResult(id, id, "bob:" + idSuffix, SNAPSHOT + "::bob:" + idSuffix,
                MatchPhase.CONTENT, rank, 1.0, List.of("contentToken"), SNAPSHOT, true,
                "Deterministic structured-content token match", Confidence.EXACT, List.of("concept_class"),
                "liquibase.changeset", "root", ModuleSource.DEFAULTED, loc, contentMatch);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> compact(List<RankedResult> results) {
        List<String> ids = results.stream().map(RankedResult::id).toList();
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>(
                "generation-148", results, results.size() + " result(s)", ids, false, 8192, null,
                List.of(), ResponseConfidenceCalculator.fromRankedResults(results));
        return (Map<String, Object>) ResponseJson.compact(
                SearchArtifactsTool.toPayload(response, DetailLevel.FULL));
    }
}
