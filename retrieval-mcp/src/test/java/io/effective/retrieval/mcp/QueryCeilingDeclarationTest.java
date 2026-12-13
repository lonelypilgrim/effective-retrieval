package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import org.junit.jupiter.api.Test;

/**
 * Feature 392 (T023, FR-006, FR-010, SC-008, contract C3/C4): the SERVED documentation states the
 * ceiling and its unit from the one constant, and the constant sits below the transport frame cap
 * by construction.
 *
 * <p>Asserted against what an agent reads ({@code ToolDocsService.docs}), not the resource file,
 * for the same reason {@code SearchControlsDeclarationTest} is.
 */
class QueryCeilingDeclarationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOOL = "search_artifacts";
    private static final int CEILING = QueryGuardBounds.CEILING;

    @Test
    void theServedSchemaDeclaresTheCeilingAsMaxLengthWithTheUnitAndTheCode() {
        JsonNode query = JSON.valueToTree(ToolDocsService.docs(TOOL, "params")).path("properties").path("query");

        assertThat(query.path("maxLength").isInt()).as("maxLength is a JSON integer").isTrue();
        assertThat(query.path("maxLength").intValue()).isEqualTo(CEILING);
        assertThat(query.path("description").asText())
                .contains(String.valueOf(CEILING))
                .contains("code points")
                .contains(SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED);
    }

    @Test
    void everyServedProseMentionOfTheCeilingCarriesTheConstant() {
        // The confirmation pass found two literal 25000s in served descriptions (queryMode, and the
        // output-schema diagnostics prose) that no test pinned; a changed constant would leave them
        // stale silently. Each is now phrased "ceiling of <N> code points" and asserted here.
        JsonNode params = JSON.valueToTree(ToolDocsService.docs(TOOL, "params")).path("properties");
        assertThat(params.path("queryMode").path("description").asText())
                .contains("ceiling of " + CEILING + " code points");
        String output = JSON.valueToTree(ToolDocsService.docs(TOOL, "output")).toString();
        assertThat(output).contains("ceiling of " + CEILING + " code points");
        // Strip ONLY the pinned carriers (each asserted above or here from the constant), then demand
        // that no digits of the ceiling remain. The first draft stripped every occurrence of the
        // number before looking for it -- a guard that could not fail (the confirmation pass named
        // it). This one fails on any 25000 that is not one of the five known phrases.
        String everything = JSON.valueToTree(ToolDocsService.docs(TOOL, "all")).toString()
                + SearchArtifactsTool.MANUAL;
        String residual = everything
                .replace("\"maxLength\":" + CEILING, "")
                .replace("at most " + CEILING + " Unicode code points", "")
                .replace("between " + QueryGuardBounds.THRESHOLD + " and " + CEILING + " code points", "")
                .replace("ceiling of " + CEILING + " code points", "")
                .replace("over " + CEILING + " code points", "");
        assertThat(residual)
                .as("an unpinned literal of the ceiling in the served text or the sentence")
                .doesNotContain(String.valueOf(CEILING));
        assertThat(everything).as("the residual check is not vacuous: the carriers are present")
                .contains("\"maxLength\":" + CEILING).contains("over " + CEILING + " code points");
    }

    @Test
    void theServedToolSentenceStatesTheCeilingTheUnitAndTheCode() {
        String served = JSON.valueToTree(ToolDocsService.docs(TOOL, "all")).toString();

        // The sentence carries the number and the unit; the CODE lives on the schema's `query`
        // description (asserted above) -- the 220-character description gate (DescriptionQualityGateTest)
        // leaves no room for the code in the sentence, and 389 hit the same wall.
        assertThat(SearchArtifactsTool.MANUAL).contains(CEILING + " code points").contains("refused");
        assertThat(SearchArtifactsTool.MANUAL.length()).as("description gate").isLessThanOrEqualTo(220);
        assertThat(served).as("the served docs carry the one constant's sentence AND the code (from the schema)")
                .contains(CEILING + " code points")
                .contains(SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED);
    }

    @Test
    void theCeilingSitsBelowTheTransportFrameCapByConstruction() {
        // Twelve bytes is the worst case for one code point inside a JSON string: a surrogate pair
        // written as two `\\uXXXX` escapes. A query at the ceiling can therefore always be framed, so
        // the ceiling -- not the frame cap -- is the bound a caller meets (FR-006 / FR-012).
        assertThat((long) CEILING * 12L).isLessThan(McpServerMain.MAX_FRAME_BYTES);
        assertThat(McpServerMain.MAX_FRAME_BYTES).as("FR-012: the frame cap is unchanged").isEqualTo(1_048_576);
    }

    @Test
    void theCeilingIsTheDecisionsVerdict() {
        // The value, pinned as a literal. `CEILING == 25 * THRESHOLD` is how the constant is DEFINED, so
        // asserting it would be a tautology (the final review named it); the verdict of the
        // pre-registered rule (measurement/decision.md) is the only thing that can pin the number.
        assertThat(CEILING).isEqualTo(25_000);
        assertThat(QueryGuardBounds.THRESHOLD).as("384's threshold is unchanged").isEqualTo(1_000);
    }
}
