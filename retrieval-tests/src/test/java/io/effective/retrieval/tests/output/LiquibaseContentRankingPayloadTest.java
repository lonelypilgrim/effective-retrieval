package io.effective.retrieval.tests.output;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContentMatchEvidence;
import io.effective.retrieval.core.api.model.ContentMatchRole;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 146 (T020/T024): the {@code contentMatchRole} + {@code matchedTable} keys in the shared search
 * payload — emitted only when present (absence rule), hoisted into {@code dataDefaults} iff constant
 * across a homogeneous page (rank never hoisted), reconstructed losslessly; and the {@code
 * responseConfidence} aggregate is order-independent (byte-identical under the defines-first reorder).
 */
class LiquibaseContentRankingPayloadTest {

    private static final String SNAPSHOT = "db/changelog.xml";

    private static RankedResult changeset(String idSuffix, int rank, ContentMatchRole role, String table) {
        String id = "liquibase.changeset:" + idSuffix;
        SourceLocation loc = new SourceLocation(SNAPSHOT, 100 + rank, 100 + rank,
                RangePrecision.DECLARATION_LINE, CoordinateSource.PRIMARY_EVIDENCE);
        ContentMatchEvidence cm = role == null ? null : new ContentMatchEvidence(role, table);
        return new RankedResult(id, id, "bob:" + idSuffix, SNAPSHOT + "::bob:" + idSuffix,
                MatchPhase.CONTENT, rank, 1.0, List.of("contentToken"), SNAPSHOT, true,
                "Deterministic structured-content token match", Confidence.EXACT, List.of(table),
                "liquibase.changeset", "root", ModuleSource.DEFAULTED, loc, cm);
    }

    private static AgentNavigationResponse<RankedResult> response(List<RankedResult> results) {
        List<String> ids = results.stream().map(RankedResult::id).toList();
        return new AgentNavigationResponse<>("generation-146", results, results.size() + " result(s)",
                ids, false, 8192, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(results));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> compact(List<RankedResult> results) {
        return (Map<String, Object>) ResponseJson.compact(
                SearchArtifactsTool.toPayload(response(results), DetailLevel.FULL));
    }

    @Test
    @SuppressWarnings("unchecked")
    void homogeneousReferencesPageHoistsRoleAndTableButNotRank() {
        List<RankedResult> results = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            results.add(changeset("alter" + i, i, ContentMatchRole.REFERENCES, "concept_class"));
        }
        Map<String, Object> compacted = compact(results);

        Map<String, Object> dataDefaults = (Map<String, Object>) compacted.get("dataDefaults");
        assertThat(dataDefaults).isNotNull();
        assertThat(dataDefaults.get("contentMatchRole")).isEqualTo("REFERENCES");
        assertThat(dataDefaults.get("matchedTable")).isEqualTo("concept_class");
        assertThat(dataDefaults).doesNotContainKey("rank"); // rank varies, never hoisted

        List<Map<String, Object>> records = (List<Map<String, Object>>) compacted.get("data");
        assertThat(records).hasSize(10);
        for (Map<String, Object> record : records) {
            assertThat(record).doesNotContainKeys("contentMatchRole", "matchedTable"); // hoisted away
            assertThat(record).containsKey("rank");
            // Lossless reconstruction via {...dataDefaults, ...record}.
            Map<String, Object> reconstructed = new LinkedHashMap<>(dataDefaults);
            reconstructed.putAll(record);
            assertThat(reconstructed.get("contentMatchRole")).isEqualTo("REFERENCES");
            assertThat(reconstructed.get("matchedTable")).isEqualTo("concept_class");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void mixedRolePageRetainsRolePerRecord() {
        List<RankedResult> results = new ArrayList<>();
        results.add(changeset("create", 1, ContentMatchRole.DEFINES, "concept_class"));
        for (int i = 1; i <= 9; i++) {
            results.add(changeset("alter" + i, i + 1, ContentMatchRole.REFERENCES, "concept_class"));
        }
        Map<String, Object> compacted = compact(results);

        // matchedTable is constant ⇒ hoisted. Feature 407: one DEFINES among ten rows is within the
        // floor(N/10) dissenter allowance, so REFERENCES is hoisted too and the DEFINES row keeps its
        // own value. The property this test protects — every record's role survives — is asserted
        // on the merged-back rows, the way any reader sees them.
        Map<String, Object> dataDefaults =
                (Map<String, Object>) compacted.getOrDefault("dataDefaults", Map.of());
        assertThat(dataDefaults).containsEntry("contentMatchRole", "REFERENCES");

        List<Map<String, Object>> records = (List<Map<String, Object>>) compacted.get("data");
        assertThat(records.get(0)).containsEntry("contentMatchRole", "DEFINES");
        for (int i = 0; i < records.size(); i++) {
            Map<String, Object> merged = new java.util.LinkedHashMap<>(dataDefaults);
            merged.putAll(records.get(i));
            assertThat(merged.get("contentMatchRole")).isEqualTo(i == 0 ? "DEFINES" : "REFERENCES");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void nonContentResultOmitsBothKeys() {
        RankedResult exact = new RankedResult("java.class:Widget", "java.class:Widget", "Widget",
                "com.example.Widget", MatchPhase.EXACT, 1, 1.0, List.of("name"), "src/Widget.java:L1",
                true, "exact", Confidence.EXACT, List.of(), "java.class", "orders", ModuleSource.DECLARED,
                null, null);
        Map<String, Object> compacted = compact(List.of(exact));
        List<Map<String, Object>> records = (List<Map<String, Object>>) compacted.get("data");
        assertThat(records.get(0)).doesNotContainKeys("contentMatchRole", "matchedTable");
        Map<String, Object> dataDefaults =
                (Map<String, Object>) compacted.getOrDefault("dataDefaults", Map.of());
        assertThat(dataDefaults).doesNotContainKeys("contentMatchRole", "matchedTable");
    }

    @Test
    void responseConfidenceAggregateIsByteIdenticalUnderReorder() {
        // Same multiset, two orders (one defines-first, one defines-last) → identical aggregate.
        RankedResult defines = changeset("create", 1, ContentMatchRole.DEFINES, "concept_class");
        RankedResult ref1 = changeset("alter1", 2, ContentMatchRole.REFERENCES, "concept_class");
        RankedResult ref2 = changeset("alter2", 3, ContentMatchRole.REFERENCES, "concept_class");

        ResponseConfidence definesFirst =
                ResponseConfidenceCalculator.fromRankedResults(List.of(defines, ref1, ref2));
        ResponseConfidence definesLast =
                ResponseConfidenceCalculator.fromRankedResults(List.of(ref1, ref2, defines));

        assertThat(definesLast.highest()).isEqualTo(definesFirst.highest());
        assertThat(definesLast.lowest()).isEqualTo(definesFirst.lowest());
        assertThat(definesLast.countsByBand()).isEqualTo(definesFirst.countsByBand());
    }
}
