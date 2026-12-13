package io.effective.retrieval.tests.output;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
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

/**
 * Guards the scenario the 2026-06-05 post-fixes-repeat3-rerun2 OpenMRS benchmark mis-flagged as a
 * "Liquibase confidence metadata regression" (rows 022/060). After feature 144/145 widened the
 * deterministic {@link MatchPhase#CONTENT} match, every returned {@code liquibase.changeset} on the
 * page became homogeneous ({@code EXACT}/{@code CONTENT}/score 1.0). That homogeneity is precisely the
 * precondition that lets feature 130's {@code ArrayDefaultsHoister} hoist the constant
 * {@code confidence}/{@code matchPhase}/{@code score}/{@code kind}/{@code evidenceAvailable} fields
 * into a sibling {@code dataDefaults} block. The per-result evidence is therefore NOT dropped — it is
 * de-duplicated losslessly. (The earlier run kept the fields per-record only because its page was
 * mixed, {@code CONTENT} + {@code BM25}, so the values were not constant.)
 *
 * <p>This test locks two invariants so a <em>genuine</em> future evidence drop is build-failing:
 * <ol>
 *   <li><b>Homogeneous CONTENT page:</b> the evidence fields move into {@code dataDefaults} (with the
 *       exact EXACT/CONTENT values) and every record reconstructs to the original confidence and
 *       match phase — lossless, never absent.</li>
 *   <li><b>Mixed CONTENT+BM25 page:</b> the differing fields stay per-record (no false hoist), so a
 *       caller can still distinguish deterministic content hits from fuzzy BM25 hits.</li>
 * </ol>
 */
class LiquibaseContentMatchCompactionTest {

    private static final String SNAPSHOT =
            "api/src/main/resources/org/openmrs/liquibase/snapshots/schema-only/"
                    + "liquibase-schema-only-2.7.x.xml";

    @Test
    @SuppressWarnings("unchecked")
    void homogeneousContentPageHoistsEvidenceIntoDataDefaultsLosslessly() {
        List<RankedResult> originals = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            originals.add(changeset("1749637305420-" + i, i, MatchPhase.CONTENT, Confidence.EXACT, 1.0));
        }

        Map<String, Object> compacted = (Map<String, Object>) ResponseJson.compact(
                SearchArtifactsTool.toPayload(response(originals), DetailLevel.FULL));

        // The evidence fields are hoisted, not lost: dataDefaults carries them verbatim.
        Map<String, Object> dataDefaults = (Map<String, Object>) compacted.get("dataDefaults");
        assertThat(dataDefaults).isNotNull();
        assertThat(dataDefaults.get("confidence")).isEqualTo("EXACT");
        assertThat(dataDefaults.get("matchPhase")).isEqualTo("CONTENT");
        assertThat(dataDefaults.get("score")).isEqualTo(1.0);
        assertThat(dataDefaults.get("kind")).isEqualTo("liquibase.changeset");
        assertThat(dataDefaults.get("evidenceAvailable")).isEqualTo(true);

        List<Map<String, Object>> records = (List<Map<String, Object>>) compacted.get("data");
        assertThat(records).hasSize(10);
        for (Map<String, Object> record : records) {
            // The hoisted constants are stripped from each record (de-dup) ...
            assertThat(record).doesNotContainKeys("confidence", "matchPhase", "score", "kind");
            // ... but rank stays per-record (it varies), and reconstruction recovers full evidence.
            assertThat(record).containsKey("rank");
            Map<String, Object> reconstructed = new LinkedHashMap<>(dataDefaults);
            reconstructed.putAll(record);
            assertThat(reconstructed.get("confidence")).isEqualTo("EXACT");
            assertThat(reconstructed.get("matchPhase")).isEqualTo("CONTENT");
            assertThat(reconstructed.get("score")).isEqualTo(1.0);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void mixedContentAndBm25PageKeepsEvidencePerRecord() {
        // 8 deterministic content hits + 2 fuzzy BM25 hits — the earlier (pre-145) page shape.
        List<RankedResult> originals = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            originals.add(changeset("1749637305420-" + i, i, MatchPhase.CONTENT, Confidence.EXACT, 1.0));
        }
        originals.add(changeset("1749637305420-90", 9, MatchPhase.BM25, Confidence.HEURISTIC, 0.41));
        originals.add(changeset("1749637305420-91", 10, MatchPhase.BM25, Confidence.HEURISTIC, 0.39));

        Map<String, Object> compacted = (Map<String, Object>) ResponseJson.compact(
                SearchArtifactsTool.toPayload(response(originals), DetailLevel.FULL));

        // confidence/matchPhase/score differ across the page, so they MUST NOT be hoisted away.
        Map<String, Object> dataDefaults =
                (Map<String, Object>) compacted.getOrDefault("dataDefaults", Map.of());
        assertThat(dataDefaults).doesNotContainKeys("confidence", "matchPhase", "score");

        List<Map<String, Object>> records = (List<Map<String, Object>>) compacted.get("data");
        assertThat(records).hasSize(10);
        for (Map<String, Object> record : records) {
            assertThat(record).containsKeys("confidence", "matchPhase", "score");
        }
        assertThat(records.get(0).get("matchPhase")).isEqualTo("CONTENT");
        assertThat(records.get(0).get("confidence")).isEqualTo("EXACT");
        assertThat(records.get(9).get("matchPhase")).isEqualTo("BM25");
        assertThat(records.get(9).get("confidence")).isEqualTo("HEURISTIC");
    }

    private static RankedResult changeset(
            String changeId, int rank, MatchPhase phase, Confidence confidence, double score) {
        String id = "liquibase.changeset:Wikum Weerakutti (generated):" + changeId + ":" + SNAPSHOT;
        String name = "Wikum Weerakutti (generated):" + changeId;
        String qualifiedName = SNAPSHOT + "::" + name; // liquibase retains qualifiedName (Rule 2a)
        SourceLocation loc = new SourceLocation(SNAPSHOT, 296 + rank, 296 + rank,
                RangePrecision.DECLARATION_LINE, CoordinateSource.PRIMARY_EVIDENCE);
        return new RankedResult(id, id, name, qualifiedName,
                phase, rank, score, List.of("content"), SNAPSHOT,
                true, "Changeset content match", confidence,
                List.of("concept_class"), "liquibase.changeset", "api", ModuleSource.DECLARED, loc);
    }

    private static AgentNavigationResponse<RankedResult> response(List<RankedResult> results) {
        List<String> ids = results.stream().map(RankedResult::id).toList();
        return new AgentNavigationResponse<>(
                "generation-liquibase-content", results, results.size() + " result(s)",
                ids, false, 4096, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(results));
    }
}
