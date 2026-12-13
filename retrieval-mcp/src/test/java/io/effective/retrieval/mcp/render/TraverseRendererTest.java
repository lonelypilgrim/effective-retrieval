package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TraverseRendererTest {

    @Test
    void markdownRendersConfidenceEmojiAndArrows() {
        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult("FRESH",
                List.of(new RetrievalService.TraversePath(
                        List.of("struts.action:workspace", "spring.bean:workspaceAction",
                                "mybatis.statement:findCustomer", "db.table:CUSTOMER"),
                        List.of("bean.backs_action", "injects", "reads"),
                        3, 0.9)),
                false, List.of());

        String rendered = new TraverseRenderer(ResponseFormat.MARKDOWN).render(result);

        assertThat(rendered).contains("# traverse — freshness=FRESH — 1 path(s)");
        assertThat(rendered).contains("🟢 confidence=0.90");
        assertThat(rendered).contains("(3 hops)");
        assertThat(rendered).contains("- struts.action:workspace");
        assertThat(rendered).contains("→ [bean.backs_action] spring.bean:workspaceAction");
        assertThat(rendered).contains("→ [injects] mybatis.statement:findCustomer");
        assertThat(rendered).contains("→ [reads] db.table:CUSTOMER");
    }

    @Test
    void plainRendersAsciiLabelsAndArrows() {
        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult("FRESH",
                List.of(new RetrievalService.TraversePath(
                        List.of("a:1", "a:2"),
                        List.of("calls"),
                        1, 0.5)),
                false, List.of());

        String rendered = new TraverseRenderer(ResponseFormat.PLAIN).render(result);

        // [LOW] for score 0.5 (in 0.35-0.65 band).
        assertThat(rendered).contains("[LOW] confidence=0.50");
        assertThat(rendered).contains("-> [calls] a:2");
        assertThat(rendered).doesNotContain("🟢")
                .doesNotContain("🟡")
                .doesNotContain("🟠")
                .doesNotContain("→");
    }

    @Test
    void emptyResultEmitsNoPathsBannerWithBand() {
        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult("FRESH",
                List.of(), false, List.of("traverse.invalid_artifact_id"));

        String md = new TraverseRenderer(ResponseFormat.MARKDOWN).render(result);
        assertThat(md).contains("🔴 No paths found");
        assertThat(md).contains("## Diagnostics").contains("traverse.invalid_artifact_id");

        String plain = new TraverseRenderer(ResponseFormat.PLAIN).render(result);
        assertThat(plain).contains("[NONE] No paths found");
    }

    @Test
    void truncatedResultAppendsFollowUpHint() {
        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult("FRESH",
                List.of(new RetrievalService.TraversePath(List.of("a:1"), List.of(), 0, 1.0)),
                true, List.of());

        String md = new TraverseRenderer(ResponseFormat.MARKDOWN).render(result);
        String plain = new TraverseRenderer(ResponseFormat.PLAIN).render(result);

        assertThat(md).contains("(truncated)").contains("💡 Next: Result truncated");
        assertThat(plain).contains("(truncated)").contains("Next: Result truncated")
                .doesNotContain("💡");
    }

    @Test
    @SuppressWarnings("unchecked")
    void targetModePayloadEmitsPerHopHopsArrayAndDiscoveryOmitsIt() {
        // Feature 176 (C1 / T017): a target-mode traverse path carries per-node sourceLocations +
        // per-edge linkReasons → the JSON payload must emit a per-path `hops` array with
        // sourceLocation/linkType/linkReason. A discovery-mode path (empty evidence lists) must have
        // NO `hops` key (Rule-1 compacted) so discovery output stays byte-identical to pre-176.
        RetrievalService.TraversePath targetPath = new RetrievalService.TraversePath(
                List.of("a:1", "a:2", "a:3"),
                List.of("calls", "reads"),
                2, 1.0,
                List.of("src/a:1.java", "src/a:2.java", "src/a:3.java"),
                List.of("calls customer", "reads customer"));
        Map<String, Object> targetPayload = TraverseRenderer.toPayload(
                new RetrievalService.TraverseResult("FRESH", List.of(targetPath), false, List.of()));

        List<Map<String, Object>> targetData = (List<Map<String, Object>>) targetPayload.get("data");
        assertThat(targetData).hasSize(1);
        List<Map<String, Object>> hops = (List<Map<String, Object>>) targetData.get(0).get("hops");
        assertThat(hops).hasSize(3);
        // Entry node: sourceLocation present, no incoming-edge link fields (compacted away).
        assertThat(hops.get(0))
                .containsEntry("artifactId", "a:1")
                .containsEntry("sourceLocation", "src/a:1.java")
                .doesNotContainKeys("linkType", "linkReason");
        // Node 2: incoming edge index 0 → calls / "calls customer".
        assertThat(hops.get(1))
                .containsEntry("artifactId", "a:2")
                .containsEntry("sourceLocation", "src/a:2.java")
                .containsEntry("linkType", "calls")
                .containsEntry("linkReason", "calls customer");
        // Node 3: incoming edge index 1 → reads / "reads customer".
        assertThat(hops.get(2))
                .containsEntry("artifactId", "a:3")
                .containsEntry("sourceLocation", "src/a:3.java")
                .containsEntry("linkType", "reads")
                .containsEntry("linkReason", "reads customer");

        // Discovery-mode path: empty evidence lists → hopsPayload returns an empty list, which
        // Rule-1 compaction drops, so the SERIALIZED payload contains no `hops` key. (The raw map
        // still carries an empty `hops`; the byte-identical-drift guarantee is at the JSON layer.)
        RetrievalService.TraversePath discoveryPath = new RetrievalService.TraversePath(
                List.of("a:1", "a:2"), List.of("calls"), 1, 1.0);
        Map<String, Object> discoveryPayload = TraverseRenderer.toPayload(
                new RetrievalService.TraverseResult("FRESH", List.of(discoveryPath), false, List.of()));
        List<Map<String, Object>> discoveryData = (List<Map<String, Object>>) discoveryPayload.get("data");
        assertThat(discoveryData).hasSize(1);
        assertThat((List<?>) discoveryData.get(0).get("hops")).isEmpty();
        String discoveryJson = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(discoveryPayload);
        assertThat(discoveryJson).doesNotContain("hops");

        // And the target-mode payload's `hops` DOES survive serialization (key present).
        String targetJson = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(targetPayload);
        assertThat(targetJson).contains("hops").contains("\"linkReason\":\"reads customer\"");
    }

    // ---- Feature 254: whyNot projection (US1/US2) ----

    /** A whyNot block for renderer tests (the classified value object). */
    private static io.effective.retrieval.core.runtime.explain.TraverseWhyNot whyNot(
            String code, String message, String recovery) {
        return new io.effective.retrieval.core.runtime.explain.TraverseWhyNot(code, message, recovery);
    }

    @Test
    void forwardNonEmptyTraverseHasNoWhyNotKeyAndIsByteIdenticalToPreFeatureGolden() {
        // US1 AC2 / FR-009 / SC-003: a non-empty (whyNot=null) payload must be byte-identical to the
        // pre-feature golden — proven by building the 4-arg (legacy) result and asserting the JSON has
        // no whyNot key.
        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult("FRESH",
                List.of(new RetrievalService.TraversePath(
                        List.of("java.class:a.b.C", "java.method:a.b.D#m()"),
                        List.of("calls"), 1, 0.9)),
                false, List.of());
        Map<String, Object> payload = TraverseRenderer.toPayload(result);

        assertThat(payload).doesNotContainKey("whyNot");
        String json = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(payload);
        assertThat(json).doesNotContain("whyNot");
    }

    @Test
    void emptyClassNodeTraverseMarkdownReplacesGenericHintWithClassifiedText() {
        // T011: markdown surface — the classified whyNot text replaces the generic empty-path hint.
        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult("FRESH",
                List.of(), false, List.of(),
                whyNot("class_node_no_incoming",
                        "'java.class:a.b.C' is a java.class node; calls edges target its java.method nodes, "
                                + "so a reverse/both traverse from the class has no incoming call edges.",
                        "Traverse from a java.method node on this class, or use impact() to find "
                                + "what depends on the class."));

        String md = new TraverseRenderer(ResponseFormat.MARKDOWN).render(result);

        assertThat(md).contains("is a java.class node").contains("impact()");
        // The generic empty-path hint is REPLACED, not appended.
        assertThat(md).doesNotContain("Try increasing maxDepth or relaxing linkTypeFilter");
    }

    @Test
    @SuppressWarnings("unchecked")
    void emptyOverloadedTraverseEmitsWhyNotObjectWithOrderedKeysAndCandidateRecovery() {
        // T016: empty overloaded-id traverse → whyNot present with code/message/recovery in order, all
        // non-null; recovery == ordered full kind:-prefixed candidate list.
        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult("FRESH",
                List.of(), false, List.of(),
                whyNot("overloaded_method_id",
                        "from id 'java.method:a.b.C#create' is a method id without a parameter signature; "
                                + "node ids are signature-qualified.",
                        "Retry with one of these candidate ids: java.method:a.b.C#create(Map), "
                                + "java.method:a.b.C#create(String,Map)"));
        Map<String, Object> payload = TraverseRenderer.toPayload(result);

        assertThat(payload).containsKey("whyNot");
        Map<String, Object> wn = (Map<String, Object>) payload.get("whyNot");
        assertThat(wn.keySet()).containsExactly("code", "message", "recovery");
        assertThat(wn.values()).doesNotContainNull();
        assertThat(wn.get("code")).isEqualTo("overloaded_method_id");
        assertThat(wn.get("message")).isEqualTo(
                "from id 'java.method:a.b.C#create' is a method id without a parameter signature; "
                        + "node ids are signature-qualified.");
        assertThat(wn.get("recovery")).isEqualTo(
                "Retry with one of these candidate ids: java.method:a.b.C#create(Map), "
                        + "java.method:a.b.C#create(String,Map)");
    }

    @Test
    void emptyTraverseWithoutWhyNotOmitsTheKey() {
        // A freshness/invalid short-circuit empty result (whyNot=null) must NOT emit the key.
        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult("NOT_INDEXED",
                List.of(), false, List.of("retrieval.not_indexed"));
        Map<String, Object> payload = TraverseRenderer.toPayload(result);

        assertThat(payload).doesNotContainKey("whyNot");
    }

    @Test
    void confidenceBandThresholds() {
        assertThat(ConfidenceBand.fromScore(1.0)).isEqualTo(ConfidenceBand.HIGH);
        assertThat(ConfidenceBand.fromScore(0.85)).isEqualTo(ConfidenceBand.HIGH);
        assertThat(ConfidenceBand.fromScore(0.84)).isEqualTo(ConfidenceBand.MEDIUM);
        assertThat(ConfidenceBand.fromScore(0.65)).isEqualTo(ConfidenceBand.MEDIUM);
        assertThat(ConfidenceBand.fromScore(0.5)).isEqualTo(ConfidenceBand.LOW);
        assertThat(ConfidenceBand.fromScore(0.35)).isEqualTo(ConfidenceBand.LOW);
        assertThat(ConfidenceBand.fromScore(0.0)).isEqualTo(ConfidenceBand.NONE);
    }

    @Test
    void responseFormatParseHandlesCasingAndFallback() {
        assertThat(ResponseFormat.parse("markdown", ResponseFormat.JSON)).isEqualTo(ResponseFormat.MARKDOWN);
        assertThat(ResponseFormat.parse("MARKDOWN", ResponseFormat.JSON)).isEqualTo(ResponseFormat.MARKDOWN);
        assertThat(ResponseFormat.parse("plain", ResponseFormat.JSON)).isEqualTo(ResponseFormat.PLAIN);
        assertThat(ResponseFormat.parse("json", ResponseFormat.MARKDOWN)).isEqualTo(ResponseFormat.JSON);
        assertThat(ResponseFormat.parse("xml", ResponseFormat.JSON)).isEqualTo(ResponseFormat.JSON);
        assertThat(ResponseFormat.parse(null, ResponseFormat.JSON)).isEqualTo(ResponseFormat.JSON);
        assertThat(ResponseFormat.parse("", ResponseFormat.JSON)).isEqualTo(ResponseFormat.JSON);
    }
}
