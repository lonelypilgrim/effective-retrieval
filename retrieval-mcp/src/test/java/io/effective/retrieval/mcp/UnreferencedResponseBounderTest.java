package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.UnreferencedResponseServedTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedReadModel;
import io.effective.retrieval.core.runtime.unreferenced.UnreferencedCursorCodec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class UnreferencedResponseBounderTest {
    static final String KEY = "artifact-gen:graph-gen";

    @ParameterizedTest
    @ValueSource(ints = {4096, 8192, 12000})
    void largestCompletePrefixPreservesEnvelopeAndCounts(int limit) throws Exception {
        Map<String, Object> page = page(30, 10, 250);
        String before = ResponseJson.toJson(page);
        JsonNode out = bound(page, limit);
        List<JsonNode> rows = expanded(out);
        int keep = rows.size();
        assertThat(keep).isBetween(1, 29);
        assertThat(rows).containsExactlyElementsOf(expanded(JSON.readTree(before)).subList(0, keep));
        assertThat(out.path("totalMatched").asInt()).isEqualTo(40);
        assertThat(out.path("omittedCount").asInt()).isEqualTo(40 - keep);
        assertThat(out.path("caveat").asText()).isEqualTo(page.get("caveat"));
        assertThat(out.path("provenance")).isEqualTo(JSON.valueToTree(page.get("provenance")));
        assertThat(out.path("diagnostics").get(0)).isEqualTo(JSON.valueToTree(((List<?>) page.get("diagnostics")).getFirst()));
        assertThat(out.path("diagnostics").size()).isEqualTo(2);
        assertThat(out.path("diagnostics").get(1).path("code").asText()).isEqualTo("find_unreferenced.delivery_truncated");
        assertThat(out.path("diagnostics").get(1).path("severity").asText()).isEqualTo("WARN");
        assertThat(out.path("delivery").path("producerRows").asInt()).isEqualTo(30);
        assertThat(out.path("delivery").path("returnedRows").asInt()).isEqualTo(keep);
        assertThat(out.path("delivery").path("byteOmittedCount").asInt()).isEqualTo(30 - keep);
        assertThat(out.path("delivery").path("remainingMatches").asInt()).isEqualTo(40 - keep);
        assertThat(out.path("delivery").has("resumable")).isFalse();
        assertThat(UnreferencedCursorCodec.decode(out.path("nextCursor").asText(), KEY).lastEmittedArtifactId())
                .isEqualTo(rows.getLast().path("artifactId").asText());
        assertThat(out.path("truncation").path("measuredOriginalSize").asInt()).isEqualTo(bytes(before));
        assertThat(out.path("truncation").path("maxResponseSize").asInt()).isEqualTo(limit);
        assertThat(out.path("truncation").path("returnedSize").asInt()).isEqualTo(bytes(ResponseJson.toJson(JSON.convertValue(out, Map.class))));
        assertThat(ResponseJson.toJson(page)).isEqualTo(before);
        // A separate oracle constructs all larger complete prefixes from literal expected identities.
        for (int count = keep + 1; count <= 30; count++) {
            ObjectNode candidate = ((ObjectNode) out).deepCopy();
            candidate.remove("resultsDefaults");
            candidate.set("results", JSON.valueToTree(expanded(JSON.readTree(before)).subList(0, count)));
            candidate.put("omittedCount", 40 - count);
            candidate.put("nextCursor", UnreferencedCursorCodec.encode(KEY, id(count - 1)));
            ((ObjectNode) candidate.path("followUpHints").get(0).path("suggestedParameters")).put("cursor", candidate.path("nextCursor").asText());
            ((ObjectNode) candidate.path("delivery")).put("returnedRows", count).put("byteOmittedCount", 30 - count).put("remainingMatches", 40 - count);
            settle(candidate);
            assertThat(bytes(ResponseJson.toJson(JSON.convertValue(candidate, Map.class))))
                    .as("larger complete prefix %s", count).isGreaterThan(limit);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"first", "envelope"})
    void impossibleWholeRowOrEnvelopeRefusesWithoutEmptySuccess(String cause) throws Exception {
        Map<String, Object> page = page(1, 0, 0);
        if (cause.equals("first")) rows(page).getFirst().put("qualifiedName", "😀".repeat(10000));
        else page.put("provenance", Map.of("evidenceLinkTypes", List.of("calls"), "activePlugins", List.of("界".repeat(10000))));
        JsonNode out = bound(page, 4096);
        assertRefusal(out, cause.equals("first") ? "first_row_too_large" : "envelope_too_large");
        assertThat(bytes(ResponseJson.toJson(JSON.convertValue(out, Map.class)))).isLessThanOrEqualTo(4096);
        assertThat(out.path("caveat").asText()).isEqualTo(FindUnreferencedReadModel.CAVEAT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"fraction", "text", "negative", "overflow", "contradiction", "duplicate", "reversed",
            "cursor-missing", "cursor-malformed", "cursor-stale", "cursor-wrong-row", "generation-null", "generation-absent",
            "generation-blank", "generation-tab", "id-tab", "id-surrogate", "prior"})
    void inconsistentPagesNeverAdvertiseUnsafeContinuation(String defect) throws Exception {
        Map<String, Object> page = page(30, 10, 250);
        switch (defect) {
            case "fraction" -> page.put("totalMatched", 40.5);
            case "text" -> page.put("omittedCount", "10");
            case "negative" -> page.put("totalMatched", -40);
            case "overflow" -> page.put("totalMatched", Long.MAX_VALUE);
            case "contradiction" -> page.put("totalMatched", 1);
            case "duplicate" -> rows(page).set(1, new LinkedHashMap<>(rows(page).getFirst()));
            case "reversed" -> java.util.Collections.reverse(rows(page));
            case "cursor-missing" -> page.remove("nextCursor");
            case "cursor-malformed" -> page.put("nextCursor", "bogus");
            case "cursor-stale" -> page.put("nextCursor", UnreferencedCursorCodec.encode("other:graph-gen", id(29)));
            case "cursor-wrong-row" -> page.put("nextCursor", UnreferencedCursorCodec.encode(KEY, id(0)));
            case "generation-null" -> page.put("graphGenerationId", null);
            case "generation-absent" -> page.remove("graphGenerationId");
            case "generation-blank" -> page.put("graphGenerationId", " ");
            case "generation-tab" -> page.put("graphGenerationId", "graph\tgen");
            case "id-tab" -> { rows(page).getFirst().put("artifactId", "\tbad"); }
            case "id-surrogate" -> { rows(page).getFirst().put("artifactId", "\uD800bad"); }
            case "prior" -> page.put("delivery", Map.of("mode", "page", "producerRows", 1));
            default -> throw new AssertionError(defect);
        }
        assertRefusal(bound(page, 4096), "inconsistent_page");
    }

    @Test
    void terminalProducerPageGetsCursorOnlyAfterByteCut() throws Exception {
        Map<String, Object> page = page(20, 0, 250);
        JsonNode out = bound(page, 8192);
        assertThat(out.path("status").asText()).isEqualTo("ok");
        int keep = expanded(out).size();
        assertThat(out.path("omittedCount").asInt()).isEqualTo(20 - keep);
        assertThat(UnreferencedCursorCodec.decode(out.path("nextCursor").asText(), KEY).lastEmittedArtifactId()).isEqualTo(id(keep - 1));
    }

    @Test
    void defensiveSecondCutAccumulatesLossWithoutDuplicatingWarningOrChangingOriginalBytes() throws Exception {
        JsonNode first = bound(page(30, 10, 250), 12000);
        JsonNode second = bound(JSON.convertValue(first, Map.class), 8192);
        int keep = expanded(second).size();
        assertThat(second.path("status").asText()).isEqualTo("ok");
        assertThat(second.path("delivery").path("producerRows").asInt()).isEqualTo(30);
        assertThat(second.path("delivery").path("byteOmittedCount").asInt()).isEqualTo(30 - keep);
        assertThat(second.path("omittedCount").asInt()).isEqualTo(40 - keep);
        assertThat(second.path("diagnostics").size()).isEqualTo(2);
        assertThat(second.path("truncation").path("measuredOriginalSize")).isEqualTo(first.path("truncation").path("measuredOriginalSize"));
        assertThat(expanded(second)).containsExactlyElementsOf(expanded(first).subList(0, keep));
    }

    @ParameterizedTest
    @MethodSource("errors")
    void hugeRealErrorCodesRetainTheirStatusAndNeverBecomeSuccess(String code) throws Exception {
        String status = code.equals("find_unreferenced.not_indexed") ? code : "find_unreferenced.invalid";
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("status", status); page.put("caveat", FindUnreferencedReadModel.CAVEAT);
        page.put("diagnostics", List.of(Map.of("code", code, "severity", "WARN", "message", "界".repeat(10000))));
        JsonNode out = bound(page, 4096);
        assertThat(out.path("status").asText()).isEqualTo(status);
        assertThat(out.path("diagnostics").get(0).path("code").asText()).isEqualTo(code);
        assertThat(out.has("nextCursor") || out.has("results")).isFalse();
        assertThat(out.path("caveat").asText()).isEqualTo(FindUnreferencedReadModel.CAVEAT);
        assertThat(bytes(ResponseJson.toJson(JSON.convertValue(out, Map.class)))).isLessThanOrEqualTo(4096);
    }
    static Stream<String> errors() { return Stream.of("find_unreferenced.invalid_mode", "find_unreferenced.invalid_link_type",
            "find_unreferenced.link_type_wrong_mode", "find_unreferenced.invalid_glob", "find_unreferenced.invalid_limit",
            "find_unreferenced.invalid_cursor", "find_unreferenced.stale_cursor", "find_unreferenced.not_indexed"); }

    @Test
    void eightRowsFitWhenSevenDoNotBecauseWholeDefaultsAreHoisted() throws Exception {
        Map<String, Object> page = page(9, 1, 0);
        for (int i = 0; i < 8; i++) {
            rows(page).get(i).put("module", "界".repeat(500));
        }
        rows(page).get(8).put("qualifiedName", "x".repeat(30000));
        Map<String, Object> seven = new LinkedHashMap<>(page);
        seven.put("results", new ArrayList<>(rows(page).subList(0, 7)));
        assertThat(bytes(ResponseJson.toJson(seven))).isGreaterThan(8192);
        JsonNode out = bound(page, 8192);
        assertThat(expanded(out)).containsExactlyElementsOf(rows(page).subList(0, 8).stream().map(JSON::valueToTree).map(n -> (JsonNode) n).toList());
        assertThat(out.path("omittedCount").asInt()).isEqualTo(2);
        assertThat(out.path("resultsDefaults").path("module").asText()).isEqualTo("界".repeat(500));
    }

    @Test
    void producerUtf16OrderingAcceptsSupplementaryBeforePrivateUseIds() throws Exception {
        Map<String, Object> page = page(3, 1, 500);
        List<String> ids = List.of("java.method:😀", "java.method:\uE000", "java.method:\uFFFF");
        for (int i = 0; i < 3; i++) rows(page).get(i).put("artifactId", ids.get(i));
        page.put("nextCursor", UnreferencedCursorCodec.encode(KEY, ids.getLast()));
        JsonNode out = bound(page, 8192);
        assertThat(out.path("status").asText()).isEqualTo("ok");
        List<JsonNode> delivered = expanded(out);
        assertThat(delivered).isNotEmpty();
        assertThat(delivered.stream().map(r -> r.path("artifactId").asText()).toList())
                .containsExactlyElementsOf(ids.subList(0, delivered.size()));
        assertThat(UnreferencedCursorCodec.decode(out.path("nextCursor").asText(), KEY).lastEmittedArtifactId())
                .isEqualTo(ids.get(delivered.size() - 1));
    }

    @ParameterizedTest
    @ValueSource(ints = {262144, 262145})
    void exactActualUtf8BoundaryPreservesFittingSupplementaryText(int target) throws Exception {
        Map<String, Object> page = page(1, 0, 0);
        rows(page).getFirst().put("name", "😀");
        int overhead = bytes(ResponseJson.toJson(page));
        rows(page).getFirst().put("name", "😀" + "x".repeat(target - overhead));
        String original = ResponseJson.toJson(page);
        assertThat(bytes(original)).isEqualTo(target);
        JsonNode out = bound(page, LIMIT);
        if (target == LIMIT) assertThat(out).isEqualTo(JSON.readTree(original));
        else assertRefusal(out, "first_row_too_large");
    }

    @Test
    void twoHundredRowsBoundCandidateWorkWithoutClaimingBoundedAllocation() throws Exception {
        List<Integer> candidates = new ArrayList<>();
        McpResponseSizer counter = new McpResponseSizer() {
            @Override public SizeEstimate estimate(Object value, int maxBytes) {
                if (value instanceof Map<?, ?> map && map.get("delivery") instanceof Map<?, ?> delivery
                        && "page".equals(delivery.get("mode"))) candidates.add(((List<?>) map.get("results")).size());
                return super.estimate(value, maxBytes);
            }
        };
        Object result = new McpResponseTruncator(counter).enforce(
                MaddSeamTestSupport.descriptor("find_unreferenced", 4096), page(200, 0, 25));
        JsonNode out = JSON.readTree(ResponseJson.toJson(result));
        assertThat(out.path("status").asText()).isEqualTo("ok");
        assertThat(candidates).isNotEmpty();
        assertThat(candidates.size()).isLessThanOrEqualTo(200);
        assertThat(candidates).doesNotHaveDuplicates().isSortedAccordingTo(java.util.Comparator.reverseOrder());
        assertThat(candidates.getLast()).isEqualTo(expanded(out).size());
    }

    @Test
    void malformedErrorDiagnosticRefusesInsteadOfThrowingFromNullCode() throws Exception {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("status", "find_unreferenced.invalid");
        input.put("diagnostics", List.of(Map.of("message", "x".repeat(10000))));
        assertRefusal(bound(input, 4096), "inconsistent_page");
    }

    @Test
    void minimalRefusalAtMaximalCountWidthsFitsTheSupportedFloor() throws Exception {
        Map<String, Object> input = page(200, Integer.MAX_VALUE - 200, 10000);
        input.put("caveat", "x".repeat(10000));
        input.put("freshness", "x".repeat(10000));
        input.put("scopeEcho", Map.of("effectiveLimit", 200, "path", "x".repeat(10000)));
        input.put("provenance", Map.of("evidenceLinkTypes", List.of("calls"), "activePlugins", List.of("x".repeat(10000))));
        JsonNode out = bound(input, 4096);
        assertRefusal(out, "envelope_too_large");
        assertThat(out.path("knownCounts").path("totalMatched").asInt()).isEqualTo(Integer.MAX_VALUE);
        assertThat(out.path("knownCounts").path("remainingMatches").asInt()).isEqualTo(Integer.MAX_VALUE);
        assertThat(out.path("knownCounts").path("producerRows").asInt()).isEqualTo(200);
        assertThat(bytes(ResponseJson.toJson(JSON.convertValue(out, Map.class)))).isLessThanOrEqualTo(4096);
        assertThat(out.path("truncation").path("omittedFields").toString()).contains("scopeEcho", "provenance", "freshness");
    }

    static JsonNode bound(Map<String, Object> page, int limit) throws Exception {
        Object out = new McpResponseTruncator().enforce(MaddSeamTestSupport.descriptor("find_unreferenced", limit), page);
        return JSON.readTree(ResponseJson.toJson(out));
    }
    static void assertRefusal(JsonNode out, String reason) {
        assertThat(out.path("status").asText()).isEqualTo("find_unreferenced.delivery_refused");
        assertThat(out.path("truncation").path("reason").asText()).isEqualTo(reason);
        for (String field : List.of("results", "resultsDefaults", "nextCursor")) assertThat(out.has(field)).as(field).isFalse();
    }
    static Map<String, Object> page(int count, int remaining, int padding) {
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("status", "ok"); page.put("generationId", "artifact-gen"); page.put("graphGenerationId", "graph-gen");
        page.put("freshness", "CURRENT"); page.put("mode", "no_incoming");
        page.put("scopeEcho", Map.of("effectiveLimit", 200, "kind", "java.method"));
        page.put("totalMatched", count + remaining);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("artifactId", id(i)); row.put("kind", "java.method"); row.put("module", "app");
            row.put("name", "m" + i + "界".repeat(padding)); row.put("qualifiedName", "pkg." + i + "😀".repeat(padding)); rows.add(row);
        }
        page.put("results", rows); page.put("omittedCount", remaining);
        if (remaining > 0 && count > 0) page.put("nextCursor", UnreferencedCursorCodec.encode(KEY, id(count - 1)));
        page.put("caveat", FindUnreferencedReadModel.CAVEAT);
        page.put("provenance", Map.of("evidenceLinkTypes", List.of("calls"), "activePlugins", List.of("fixture")));
        page.put("diagnostics", List.of(Map.of("code", "scope.warning", "severity", "WARN", "message", "This warning covers the entire query.")));
        return page;
    }
    static String id(int i) { return "java.method:pkg.C%03d#m".formatted(i); }
    @SuppressWarnings("unchecked") static List<Map<String, Object>> rows(Map<String, Object> page) { return (List<Map<String, Object>>) page.get("results"); }
    static void settle(ObjectNode page) {
        ObjectNode metadata = (ObjectNode) page.path("truncation");
        for (int i = 0; i < 10; i++) {
            int bytes = bytes(ResponseJson.toJson(JSON.convertValue(page, Map.class)));
            if (metadata.path("returnedSize").asInt() == bytes) return;
            metadata.put("returnedSize", bytes);
        }
        throw new AssertionError("size fixed point did not converge");
    }
}
