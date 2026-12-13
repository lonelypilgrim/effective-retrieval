package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.mcp.render.ImpactRenderer;
import io.effective.retrieval.mcp.render.ResponseFormat;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 492 (FR-005, research R5): an {@code impact} row reached over a link carrying {@code members} serves them
 * as {@code linkMembers}, keyed right after {@code linkSites}; every other row keeps its bytes.
 */
class ImpactLinkMembersTest {

    private static final String S = "java.class:p.S";
    private static final List<String> MEMBERS = List.of("java.field:p.S#a", "java.method:p.S#m()");

    private static ImpactHop hop(List<String> members) {
        return new ImpactHop(S, "java.class", "S", 1, "references_type", "src/S.java:3", Confidence.EXACT, null,
                List.of("field", "return"), members);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(ImpactHop... hops) {
        ImpactResult result = new ImpactResult("java.class:p.T", List.of(hops), GenerationFreshnessState.CURRENT,
                null, List.of());
        return (List<Map<String, Object>>) ImpactTool.toPayload(result).get("impacted");
    }

    @Test
    void linkMembersFollowsLinkSitesOnlyWhenPresent() {
        Map<String, Object> with = rows(hop(MEMBERS)).getFirst();
        Map<String, Object> without = rows(hop(null)).getFirst();

        assertThat(with).containsEntry("linkMembers", MEMBERS);
        List<String> keys = new ArrayList<>(with.keySet());
        assertThat(keys.subList(keys.size() - 2, keys.size())).containsExactly("linkSites", "linkMembers");
        // Byte identity: the row without members is the row with them, minus that one key.
        Map<String, Object> stripped = new LinkedHashMap<>(with);
        stripped.remove("linkMembers");
        assertThat(without).isEqualTo(stripped).doesNotContainKey("linkMembers");
        assertThat(new ArrayList<>(without.keySet())).isEqualTo(new ArrayList<>(stripped.keySet()));
        // An empty list normalises to absent.
        assertThat(rows(hop(List.of())).getFirst()).isEqualTo(without);
    }

    @Test
    void theRendererWritesAMembersLineAfterTheSitesLine() {
        ImpactHop plain = new ImpactHop("java.method:p.C#use()", "java.method", "use", 1, "calls", null,
                Confidence.EXACT);
        String text = new ImpactRenderer(ResponseFormat.PLAIN).render(new ImpactResult("java.class:p.T",
                List.of(hop(MEMBERS), plain), GenerationFreshnessState.CURRENT, null, List.of()));

        assertThat(text).contains("- sites: field, return\n- members: java.field:p.S#a, java.method:p.S#m()\n")
                .containsOnlyOnce("- members:");
    }

    @Test
    void theOutputSchemaDocumentsLinkMembers() throws Exception {
        try (InputStream in = ImpactLinkMembersTest.class.getClassLoader()
                .getResourceAsStream("mcp/tools/impact.schema.json")) {
            JsonNode schema = new ObjectMapper().readTree(in);
            String description = schema.findPath("impacted").path("description").asText();
            assertThat(description).contains("(492)", "linkMembers", "viaMember");
        }
    }
}
