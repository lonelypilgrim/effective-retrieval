package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (T002 / FR-038/FR-042) — the REAL day-one defer-readiness mechanism: allow-list membership +
 * the name-aware {@code candidateStats} branch. The served {@code oneOf} outputSchema is inert (not served
 * in tools/list); this asserts the concrete code wiring instead.
 */
class RelatedContextMaddReadinessTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void assembleRelatedContextIsASupportedMaddTool() {
        assertThat(MaddDeliveryDecision.isSupported("assemble_related_context")).isTrue();
    }

    @Test
    void candidateStatsSurfacesTheRelatedContextBranch() throws Exception {
        String packet = "{\"rankedResources\":[{},{}],\"relationshipPaths\":[{}],"
                + "\"evidencePacket\":[{},{},{}],\"followUpHints\":[{}],"
                + "\"omitted\":{\"resources\":4,\"links\":1,\"evidence\":2,\"paths\":1}}";
        JsonNode tree = MAPPER.readTree(packet);
        ResultStats stats = ResultStatsExtractor.extract("assemble_related_context", tree);
        assertThat(stats.candidateStats()).isNotNull();
        assertThat(stats.candidateStats())
                .containsEntry("rankedResources", 2)
                .containsEntry("relationshipPaths", 1)
                .containsEntry("evidencePacket", 3)
                .containsEntry("followUpHints", 1);
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> omitted =
                (java.util.Map<String, Object>) stats.candidateStats().get("omitted");
        assertThat(omitted).containsEntry("resources", 4).containsEntry("paths", 1);
    }

    @Test
    void anOmittedPacketListStillCountsZeroAsItDidBefore498() throws Exception {
        // Feature 498 final-review fold: an empty list is omitted from the packet wire. Pre-498 it was served
        // as [] and the deferral envelope reported 0; the count must not turn into "unknown".
        JsonNode tree = MAPPER.readTree("{\"interpretedIntent\":\"understand\",\"rankedResources\":[{}],"
                + "\"omitted\":{\"resources\":0,\"links\":0,\"evidence\":0,\"paths\":0}}");
        assertThat(ResultStatsExtractor.extract("assemble_related_context", tree).candidateStats())
                .containsEntry("rankedResources", 1)
                .containsEntry("relationshipPaths", 0)
                .containsEntry("evidencePacket", 0)
                .containsEntry("followUpHints", 0);
    }

    @Test
    void aNonPacketReportsNoListCounts() throws Exception {
        // Negative control: without the always-served `omitted`, an absent list is unknown, not 0.
        JsonNode tree = MAPPER.readTree("{\"error\":\"x\"}");
        assertThat(ResultStatsExtractor.extract("assemble_related_context", tree).candidateStats())
                .as("no counts at all, so the envelope carries no candidateStats").isNull();
    }
}
