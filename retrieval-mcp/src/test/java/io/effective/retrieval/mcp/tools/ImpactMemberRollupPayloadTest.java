package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.mcp.render.ImpactRenderer;
import io.effective.retrieval.mcp.render.ResponseFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 411 (FR-007/FR-013/FR-015): {@code viaMember} on the wire and in the renderings. It is
 * written only when present, so a response with no member-reached hop keeps its bytes.
 */
class ImpactMemberRollupPayloadTest {
    private static final String MEMBER = "java.method:p.T#a()";
    private static final ImpactHop SUBTYPE = new ImpactHop("java.class:p.S", "java.class", "S", 1, "extends",
            "src/p/S.java:L1-L9", Confidence.EXACT);
    private static final ImpactHop CALLER = new ImpactHop("java.method:p.C1#use()", "java.method", "use", 1, "calls",
            "src/p/C1.java:L3-L5", Confidence.EXACT, MEMBER);

    @Test
    void onlyAMemberReachedRowCarriesViaMemberAsItsLastKey() {
        List<Map<String, Object>> rows = rows(ImpactTool.toPayload(result(List.of(SUBTYPE, CALLER)), null));

        assertThat(rows.get(0)).doesNotContainKey("viaMember");
        List<String> withMember = new ArrayList<>(rows.get(0).keySet());
        withMember.add("viaMember");
        assertThat(new ArrayList<>(rows.get(1).keySet())).containsExactlyElementsOf(withMember);
        assertThat(rows.get(1)).containsEntry("viaMember", MEMBER)
                .containsEntry("id", "java.method:p.C1#use()")
                .containsEntry("linkType", "calls")
                .containsEntry("hopDistance", 1);
    }

    @Test
    void aResponseWithoutMemberHopsIsTheSameMapAsBeforeTheField() {
        ImpactHop legacy = new ImpactHop("java.class:p.S", "java.class", "S", 1, "extends", "src/p/S.java:L1-L9",
                Confidence.EXACT);
        ImpactHop explicitNull = new ImpactHop("java.class:p.S", "java.class", "S", 1, "extends",
                "src/p/S.java:L1-L9", Confidence.EXACT, null);

        assertThat(ImpactTool.toPayload(result(List.of(explicitNull)), null))
                .isEqualTo(ImpactTool.toPayload(result(List.of(legacy)), null));
    }

    @Test
    void markdownNamesTheMemberUnderTheLinkLine() {
        String text = new ImpactRenderer(ResponseFormat.MARKDOWN).render(result(List.of(SUBTYPE, CALLER)));

        assertThat(text).contains("- via: [calls]\n- via member: " + MEMBER + "\n- confidence: EXACT\n");
        assertThat(text).containsOnlyOnce("- via member:");
    }

    @Test
    void plainNamesTheMemberUnderTheLinkLine() {
        String text = new ImpactRenderer(ResponseFormat.PLAIN).render(result(List.of(SUBTYPE, CALLER)));

        assertThat(text).contains("- via: [calls]\n- via member: " + MEMBER + "\n- confidence: EXACT\n");
        assertThat(text).containsOnlyOnce("- via member:");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> payload) {
        return (List<Map<String, Object>>) payload.get("impacted");
    }

    private static ImpactResult result(List<ImpactHop> hops) {
        return new ImpactResult("java.class:p.T", hops, null, null, List.of(),
                new ResponseConfidence(Confidence.EXACT, Confidence.EXACT, Map.of()), null, null, null);
    }
}
