package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.DiffSummary;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactOrigin;
import io.effective.retrieval.core.api.model.ImpactOrigins;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.SeedRange;
import io.effective.retrieval.core.api.model.UnmappedRegion;
import io.effective.retrieval.core.runtime.impact.multi.OriginCursor;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 531 (D4, D7, FR-016): the MCP gateway's row trim of a multi-origin {@code impact} page. The page comes
 * from the real {@link ImpactTool#toPayload} projection; the trim must keep the origin blocks and resume with the
 * fingerprinted {@link OriginCursor}, never the single-origin {@code base64(offset)} form.
 */
class ImpactRowsOriginsTruncationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String A = "java.method:com.acme.A#a()";
    private static final String B = "java.method:com.acme.B#b()";
    private static final String MISSING = "java.method:com.acme.Missing#m()";
    /** Only the producer knows the full traversal identity. */
    private static final String FINGERPRINT = "0123456789abcdef".repeat(4);
    private static final int BOUND = 8_192;

    private final McpResponseTruncator truncator = new McpResponseTruncator();

    @Test
    void aTrimmedMultiOriginPageKeepsTheOriginBlocksAndResumesWithTheFingerprintedCursor() throws Exception {
        Map<String, Object> payload = ImpactTool.toPayload(multiResult(150, 20, 80), null);

        JsonNode served = wire(bound(payload));
        int kept = served.path("impacted").size();
        String next = OriginCursor.encode(FINGERPRINT, 20 + kept);

        assertThat(kept).isBetween(1, 79);
        assertThat(ids(served)).isEqualTo(ids(wire(payload)).subList(0, kept));
        assertThat(keys(served)).startsWith("originCap", "origins").doesNotContain("originArtifactId");
        assertThat(served.path("originCap").asInt()).isEqualTo(ImpactOrigins.ORIGIN_CAP);
        assertThat(served.path("origins")).isEqualTo(wire(payload).path("origins"));
        assertThat(served.path("diff")).isEqualTo(wire(payload).path("diff"));
        assertThat(keys(served).indexOf("completeness")).isEqualTo(keys(served).indexOf("impacted") - 1);

        JsonNode info = served.path("pageInfo");
        assertThat(info.path("total").asInt()).isEqualTo(150);
        assertThat(info.path("returned").asInt()).isEqualTo(kept);
        assertThat(info.path("omittedCount").asInt()).isEqualTo(150 - 20 - kept);
        assertThat(info.path("hasMore").asBoolean()).isTrue();
        assertThat(info.path("cursor").asText()).isEqualTo(next);
        JsonNode continuation = served.path("continuation");
        assertThat(continuation.path("cursor").asText()).isEqualTo(next);
        assertThat(continuation.path("offset").asInt()).isEqualTo(20 + kept);
        assertThat(continuation.path("hasMore").asBoolean()).isTrue();
        // The producer's follow-up ended with its own cursor, so only that suffix is replaced.
        assertThat(continuation.path("followupQuery").asText())
                .isEqualTo("impact --ids '" + B + "," + A + "," + MISSING + "' --max-results 80 --cursor " + next);
        assertThat(served.path("followUpHints").get(0).path("suggestedParameters").path("cursor").asText())
                .isEqualTo(next);

        assertThat(decodedText(next)).isEqualTo("o2|" + FINGERPRINT + "|" + (20 + kept));
        assertThat(OriginCursor.decode(next, FINGERPRINT)).isEqualTo(new OriginCursor.Decoded(20 + kept, false, false));
    }

    @Test
    void aTerminalMultiOriginPageWithNoProducerCursorStillMintsTheFingerprintedForm() throws Exception {
        Map<String, Object> payload = ImpactTool.toPayload(multiResult(95, 15, 80), null);
        assertThat(payload).doesNotContainKey("continuation");

        JsonNode served = wire(bound(payload));
        int kept = served.path("impacted").size();
        String next = OriginCursor.encode(FINGERPRINT, 15 + kept);

        assertThat(kept).isBetween(1, 79);
        assertThat(served.path("pageInfo").path("cursor").asText()).isEqualTo(next);
        assertThat(served.path("pageInfo").path("omittedCount").asInt()).isEqualTo(95 - 15 - kept);
        assertThat(served.path("continuation").path("cursor").asText()).isEqualTo(next);
        assertThat(served.path("continuation").has("followupQuery")).isFalse();
        assertThat(OriginCursor.isMultiCursor(next)).isTrue();
    }

    @Test
    void aCompactedPageWhoseResolvedIdWasHoistedIntoOriginsDefaultsStillResumes() throws Exception {
        Map<String, Object> payload = ImpactTool.toPayload(multiResult(150, 20, 80), null);
        Map<String, Object> originA = origins(payload).stream().map(o -> map(o))
                .filter(o -> A.equals(o.get("resolvedId"))).findFirst().orElseThrow();
        originA.remove("resolvedId");
        payload.put("originsDefaults", Map.of("resolvedId", A));

        JsonNode served = wire(bound(payload));
        int kept = served.path("impacted").size();

        assertThat(kept).isBetween(1, 79);
        assertThat(served.path("pageInfo").path("cursor").asText()).isEqualTo(OriginCursor.encode(FINGERPRINT,
                20 + kept));
    }

    @ParameterizedTest
    @ValueSource(strings = {"singleFormCursor", "otherOriginSet", "originLostItsResolvedId"})
    void aMultiOriginPageWhoseCursorDoesNotMatchItsOriginsIsNeverResumed(String defect) throws Exception {
        Map<String, Object> payload = ImpactTool.toPayload(multiResult(150, 20, 80), null);
        Map<String, Object> info = map(payload.get("pageInfo"));
        Map<String, Object> continuation = map(payload.get("continuation"));
        switch (defect) {
            case "singleFormCursor" -> {
                info.put("cursor", single(100));
                continuation.put("cursor", single(100));
            }
            case "otherOriginSet" -> {
                info.put("cursor", OriginCursor.encode("a".repeat(64), 100));
                continuation.put("cursor", OriginCursor.encode("a".repeat(64), 100));
            }
            case "originLostItsResolvedId" -> map(origins(payload).get(0)).remove("resolvedId");
            default -> throw new AssertionError(defect);
        }

        JsonNode served = wire(bound(payload));

        assertThat(served.path("impacted").size()).isBetween(1, 79);
        assertThat(served.path("pageInfo").has("cursor")).isFalse();
        assertThat(served.path("pageInfo").has("total")).isFalse();
        assertThat(served.path("pageInfo").has("omittedCount")).isFalse();
        assertThat(served.path("pageInfo").path("hasMore").asBoolean()).isTrue();
        assertThat(served.has("continuation")).isFalse();
        assertThat(served.path("followUpHints").get(0).path("reason").asText()).isEqualTo(
                "The page position is inconsistent, so this response cannot be resumed safely. Retry the original "
                        + "impact query with a smaller page.");
        assertThat(served.path("origins")).hasSize(3);
    }

    @Test
    void theSameRowsOnASingleOriginPageKeepTheBase64OffsetCursor() throws Exception {
        List<ImpactHop> rows = multiResult(150, 20, 80).impacted().stream().map(row -> row.withReachedFrom(null))
                .toList();
        String producerCursor = single(100);
        ImpactResult singleResult = new ImpactResult(A, rows, GenerationFreshnessState.CURRENT,
                new ContinuationMetadata(producerCursor, 100, "impact '" + A + "' --cursor " + producerCursor,
                        List.of(), true, List.of()), List.of(), null,
                new PageInfo(150, 80, true, 50, producerCursor, 100_000, 25_000));

        JsonNode served = wire(bound(ImpactTool.toPayload(singleResult, null)));
        int kept = served.path("impacted").size();
        String next = served.path("continuation").path("cursor").asText();

        assertThat(keys(served)).first().isEqualTo("originArtifactId");
        assertThat(served.has("origins")).isFalse();
        assertThat(next).isEqualTo(single(20 + kept));
        assertThat(served.path("pageInfo").path("cursor").asText()).isEqualTo(next);
        assertThat(decodedText(next)).isEqualTo(Integer.toString(20 + kept));
        assertThat(OriginCursor.isMultiCursor(next)).isFalse();
        assertThat(served.path("continuation").path("followupQuery").asText())
                .isEqualTo("impact '" + A + "' --cursor " + next);
    }

    @ParameterizedTest
    @ValueSource(strings = {"noDigest", "malformed", "noOrigins", "terminalCursor", "terminalContinuation",
            "missingCursor", "missingContinuation", "contradictoryOffset", "singleAndMulti"})
    void noCursorCanBeRecoveredFromAnIncompleteOrContradictoryCarrier(String defect) throws Exception {
        boolean terminal = !defect.startsWith("missing") && !defect.equals("contradictoryOffset");
        var result = multiResult(terminal ? 100 : 150, 20, 80);
        var payload = ImpactTool.toPayload(result);
        switch (defect) {
            case "noDigest" -> payload.remove("cursorFingerprint");
            case "malformed" -> payload.put("cursorFingerprint", "x".repeat(64));
            case "noOrigins" -> payload.remove("origins");
            case "terminalCursor" -> map(payload.get("pageInfo")).put("cursor", OriginCursor.encode(FINGERPRINT, 100));
            case "terminalContinuation" -> payload.put("continuation", Map.of("cursor", OriginCursor.encode(FINGERPRINT, 100)));
            case "missingCursor" -> map(payload.get("pageInfo")).remove("cursor");
            case "missingContinuation" -> payload.remove("continuation");
            case "contradictoryOffset" -> map(payload.get("continuation")).put("offset", 7);
            case "singleAndMulti" -> payload.put("originArtifactId", A);
            default -> throw new AssertionError(defect);
        }
        JsonNode cut = wire(bound(payload));
        assertThat(cut.path("impacted").size()).isBetween(1, 79);
        assertThat(cut.has("continuation")).isFalse();
        assertThat(cut.path("pageInfo").has("cursor")).isFalse();
        assertThat(cut.path("pageInfo").has("total")).isFalse();
        assertThat(cut.path("pageInfo").path("hasMore").asBoolean()).isTrue();
        assertThat(cut.at("/followUpHints/0/reason").asText()).contains("cannot be resumed safely");
        assertThat(cut.path("diagnostics").toString()).contains("retrieval.response_truncated");
    }

    @Test
    void anUnrecognizedCommandSuffixIsDroppedWhileThePatchRemainsUsable() throws Exception {
        var payload = ImpactTool.toPayload(multiResult(150, 20, 80));
        var continuation = map(payload.get("continuation"));
        String prior = continuation.get("cursor").toString();
        assertThat(prior).endsWith("=");
        continuation.put("followupQuery", "impact --ids 'a,b' --cursor '" + prior + "'");
        JsonNode cut = wire(bound(payload));
        int count = cut.path("impacted").size();
        String adjusted = OriginCursor.encode(FINGERPRINT, 20 + count);
        assertThat(cut.at("/continuation/cursor").asText()).isEqualTo(adjusted);
        assertThat(cut.at("/continuation/followupQuery").isMissingNode()).isTrue();
        assertThat(cut.at("/followUpHints/0/suggestedParameters/cursor").asText()).isEqualTo(adjusted);
        assertThat(cut.toString()).doesNotContain(prior);
    }

    @Test
    void diffAloneStillIdentifiesAnIncompleteMultiPage() throws Exception {
        var page = ImpactTool.toPayload(multiResult(150, 20, 80), null);
        page.remove("origins");
        page.remove("originCap");
        page.remove("cursorFingerprint");
        page.put("diff", Map.of("changedFiles", 1));
        assertThat(RowCarrier.of(page)).hasValueSatisfying(carrier -> assertThat(carrier).isInstanceOf(ImpactRows.class));
        JsonNode cut = wire(bound(page));
        assertThat(cut.path("impacted").size()).isBetween(1, 79);
        assertThat(cut.has("continuation")).isFalse();
        assertThat(cut.path("pageInfo").has("cursor")).isFalse();
        assertThat(cut.path("diagnostics").toString()).contains("retrieval.response_truncated");
    }

    @Test
    void anOriginBlockLargerThanTheBoundFallsBackToTheMinimalEnvelope() throws Exception {
        List<ImpactOrigin> many = IntStream.range(0, ImpactOrigins.ORIGIN_CAP)
                .mapToObj(i -> "java.method:com.acme.Origin%02d%s#m()".formatted(i, "y".repeat(200)))
                .map(id -> new ImpactOrigin(id, ImpactOrigin.RESOLVED, id, null, null, null, null)).toList();
        ImpactResult base = multiResult(80, 0, 80);
        ImpactResult wide = new ImpactResult(null, base.impacted(), GenerationFreshnessState.CURRENT, null,
                List.of(), null, base.pageInfo(), null, null, null, new ImpactOrigins(ImpactOrigins.ORIGIN_CAP,
                        many, null));

        JsonNode served = wire(bound(ImpactTool.toPayload(wide, null), 4_096));

        assertThat(keys(served)).containsExactly("truncated", "freshnessState", "completeness", "truncation",
                "diagnostics", "followUpHints");
        assertThat(served.path("freshnessState").asText()).isEqualTo("CURRENT");
        assertThat(served.path("completeness").path("state").asText()).isEqualTo("budget-partial");
        assertThat(served.path("truncation").path("reason").asText()).isEqualTo("envelope_too_large");
        assertThat(served.path("truncation").path("droppedResults").asInt()).isEqualTo(80);
        assertThat(served.path("diagnostics").get(0).path("code").asText()).isEqualTo("retrieval.response_truncated");
    }

    /** Rows {@code start..start+count} of a {@code total}-row merged list, as the multi-origin read model pages it. */
    private static ImpactResult multiResult(int total, int start, int count) {
        int end = start + count;
        boolean more = end < total;
        String cursor = more ? OriginCursor.encode(FINGERPRINT, end) : null;
        List<ImpactHop> rows = new ArrayList<>();
        for (int i = start; i < end; i++) {
            rows.add(new ImpactHop("java.method:com.acme.C%06d%s#run()".formatted(i, "x".repeat(400)),
                    "java.method", "run", 1, "calls", "src/C" + i + ".java:L" + (i + 1) + "-L" + (i + 4),
                    i % 10 == 0 ? Confidence.HEURISTIC : Confidence.EXACT, null, null, null, null,
                    i % 2 == 0 ? List.of(A) : List.of(A, B)));
        }
        List<ImpactOrigin> origins = List.of(
                new ImpactOrigin(B, ImpactOrigin.RESOLVED, B, null, null,
                        List.of(new SeedRange("src/B.java", "HEAD", 4, 6)), null),
                new ImpactOrigin(A, ImpactOrigin.RESOLVED, A, null, List.of(B),
                        List.of(new SeedRange("src/A.java", "HEAD", 9, 9)), null),
                new ImpactOrigin(MISSING, ImpactOrigin.NOT_FOUND, null, null, null, null, null));
        DiffSummary diff = new DiffSummary("abc123", "WORKTREE", 3, 2, 1, 0, null, 2,
                List.of(new UnmappedRegion("img.png", null, null, null, "BINARY", null)), 1, Map.of("BINARY", 1),
                null);
        ContinuationMetadata continuation = more ? new ContinuationMetadata(cursor, end,
                "impact --ids '" + B + "," + A + "," + MISSING + "' --max-results " + count + " --cursor " + cursor,
                List.of("lower max_depth", "raise max_results"), true, List.of()) : null;
        return new ImpactResult(null, rows, GenerationFreshnessState.CURRENT, continuation, List.of(), null,
                new PageInfo(total, count, more, total - end, cursor, 100_000, 25_000), null, null, null,
                new ImpactOrigins(ImpactOrigins.ORIGIN_CAP, origins, diff,
                        new ImpactOrigins.CursorIdentity(FINGERPRINT, "a", "a", "epoch")));
    }

    private Map<String, Object> bound(Map<String, Object> page) {
        return bound(page, BOUND);
    }

    private Map<String, Object> bound(Map<String, Object> page, int bytes) {
        Object result = truncator.enforce(MaddSeamTestSupport.descriptor("impact", bytes), page);
        assertThat(result).as("a multi-origin impact page is trimmed by rows").isInstanceOf(Map.class);
        return map(result);
    }

    private static String single(int offset) {
        return Base64.getEncoder().encodeToString(Integer.toString(offset).getBytes(StandardCharsets.UTF_8));
    }

    private static String decodedText(String cursor) {
        return new String(Base64.getDecoder().decode(cursor), StandardCharsets.UTF_8);
    }

    private static JsonNode wire(Object value) throws Exception {
        return JSON.readTree(ResponseJson.toJson(value));
    }

    private static List<String> keys(JsonNode node) {
        List<String> keys = new ArrayList<>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    private static List<String> ids(JsonNode page) {
        List<String> ids = new ArrayList<>();
        page.path("impacted").forEach(row -> ids.add(row.path("id").asText()));
        return ids;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> origins(Map<String, Object> payload) {
        return (List<Object>) payload.get("origins");
    }
}
