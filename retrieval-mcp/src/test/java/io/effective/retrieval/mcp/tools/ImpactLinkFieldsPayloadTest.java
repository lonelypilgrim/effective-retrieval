package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.mcp.render.ImpactRenderer;
import io.effective.retrieval.mcp.render.ResponseFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 529 (FR-004, FR-005, US1 AS1/AS4): an {@code impact} row whose link has served fields carries them as
 * {@code linkFields}, keyed last (after 490's {@code linkSites} and 492's {@code linkMembers}); the markdown and plain
 * renderers print one {@code - fields:} line after the {@code - members:} line; every other row keeps its bytes.
 */
class ImpactLinkFieldsPayloadTest {

    private static final String CLIENT = "java.method:c.LoanClient#get()";

    private static Map<String, Object> ordered(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private static final Map<String, Object> FIELDS = ordered("verb", "GET", "clientPath", "/loans/{id}",
            "matchedPattern", "/loans/{id}");

    private static ImpactHop hop(Map<String, Object> fields) {
        return new ImpactHop(CLIENT, "java.method", "get", 1, "acme.feign.invokes", "src/LoanClient.java:7",
                Confidence.INFERRED, null, List.of("field"), List.of("java.field:c.LoanClient#api"), fields);
    }

    private static ImpactResult result(ImpactHop... hops) {
        return new ImpactResult("java.method:s.LoanApi#get()", List.of(hops), GenerationFreshnessState.CURRENT,
                null, List.of());
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(ImpactHop... hops) {
        return (List<Map<String, Object>>) ImpactTool.toPayload(result(hops)).get("impacted");
    }

    @Test
    @SuppressWarnings("unchecked")
    void linkFieldsIsTheExactObjectKeyedLastOnlyWhenPresent() {
        Map<String, Object> with = rows(hop(FIELDS)).getFirst();
        Map<String, Object> without = rows(hop(null)).getFirst();

        assertThat(with).containsEntry("linkFields", FIELDS);
        assertThat(new ArrayList<>(((Map<String, Object>) with.get("linkFields")).keySet()))
                .containsExactly("verb", "clientPath", "matchedPattern");
        List<String> keys = new ArrayList<>(with.keySet());
        assertThat(keys.subList(keys.size() - 3, keys.size()))
                .containsExactly("linkSites", "linkMembers", "linkFields");
        // Byte identity: the row without fields is the row with them, minus that one key, in the same order.
        Map<String, Object> stripped = new LinkedHashMap<>(with);
        stripped.remove("linkFields");
        assertThat(without).isEqualTo(stripped).doesNotContainKey("linkFields");
        assertThat(new ArrayList<>(without.keySet())).isEqualTo(new ArrayList<>(stripped.keySet()));
        // An empty object normalises to absent.
        assertThat(rows(hop(Map.of())).getFirst()).isEqualTo(without);
    }

    @Test
    void thePlainRendererWritesAFieldsLineAfterTheMembersLine() {
        ImpactHop plain = new ImpactHop("java.method:c.Other#x()", "java.method", "x", 2, "calls", null,
                Confidence.EXACT);
        String text = new ImpactRenderer(ResponseFormat.PLAIN).render(result(hop(FIELDS), plain));

        assertThat(text).contains("- members: java.field:c.LoanClient#api\n"
                + "- fields: verb=GET; clientPath=/loans/{id}; matchedPattern=/loans/{id}\n")
                .containsOnlyOnce("- fields:");
    }

    @Test
    void theMarkdownRendererWritesTheSameLine() {
        String text = new ImpactRenderer(ResponseFormat.MARKDOWN).render(result(hop(FIELDS)));

        assertThat(text).contains("- fields: verb=GET; clientPath=/loans/{id}; matchedPattern=/loans/{id}\n")
                .containsOnlyOnce("- fields:");
    }

    @Test
    void aListValueIsJoinedByCommaAndAFieldsOnlyRowHasJustTheFieldsLine() {
        ImpactHop listed = new ImpactHop(CLIENT, "java.method", "get", 1, "acme.feign.invokes", null,
                Confidence.INFERRED, null, null, null, ordered("verbs", List.of("GET", "HEAD"), "count", 2));
        String text = new ImpactRenderer(ResponseFormat.PLAIN).render(result(listed));

        assertThat(text).contains("- fields: verbs=GET, HEAD; count=2\n").doesNotContain("- sites:")
                .doesNotContain("- members:");
    }

    @Test
    void aRowWithoutFieldsRendersExactlyAsBefore() {
        String without = new ImpactRenderer(ResponseFormat.PLAIN).render(result(hop(null)));
        String with = new ImpactRenderer(ResponseFormat.PLAIN).render(result(hop(FIELDS)));

        assertThat(without).doesNotContain("- fields:");
        assertThat(with.replace("- fields: verb=GET; clientPath=/loans/{id}; matchedPattern=/loans/{id}\n", ""))
                .isEqualTo(without);
    }
}
