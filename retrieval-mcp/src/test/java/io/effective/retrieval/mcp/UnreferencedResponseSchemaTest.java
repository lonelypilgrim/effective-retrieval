package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.UnreferencedResponseBounderTest.*;
import static io.effective.retrieval.mcp.UnreferencedResponseServedTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import io.effective.retrieval.mcp.tools.FindUnreferencedTool;
import io.effective.retrieval.mcp.tools.GetToolDocsTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Value validation reads actual compact get_tool_docs replies, including compaction of schema objects. */
class UnreferencedResponseSchemaTest {
    @TempDir Path root;
    private static final Map<String, JsonNode> SCHEMAS = new java.util.concurrent.ConcurrentHashMap<>();

    static JsonNode schema(String tool) {
        return SCHEMAS.computeIfAbsent(tool, name -> {
            try {
                MaddSeamTestSupport seam = new MaddSeamTestSupport();
                GetToolDocsTool docs = new GetToolDocsTool();
                seam.gateway.register(docs.descriptor(), docs::handle);
                return seam.call("get_tool_docs", Map.of("toolName", name, "section", "output"));
            } catch (Exception ex) { throw new AssertionError("Cannot read actual served schema", ex); }
        });
    }
    static boolean matches(String tool, JsonNode out) { return FactResponseSchemaTest.matchesSchema(schema(tool), out); }

    @Test
    void nestedAlternativesAndForbiddenPresenceHaveIndependentNegativeOracles() throws Exception {
        JsonNode rule = JSON.readTree("""
                {"type":"object","required":["status","caveat"],"oneOf":[
                 {"properties":{"status":{"const":"ok"}},"required":["freshness"]},
                 {"properties":{"status":{"const":"refused"}},"required":["reason"],
                  "not":{"anyOf":[{"required":["results"]},{"required":["nextCursor"]}]}}]}
                """);
        assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.readTree("{\"status\":\"ok\",\"caveat\":\"c\",\"freshness\":\"CURRENT\"}"))).isTrue();
        assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.readTree("{\"status\":\"ok\",\"caveat\":\"c\"}"))).isFalse();
        assertThat(FactResponseSchemaTest.matchesSchema(rule, JSON.readTree("{\"status\":\"refused\",\"caveat\":\"c\",\"reason\":\"large\"}"))).isTrue();
        for (String field : List.of("results", "nextCursor")) {
            ObjectNode out = (ObjectNode) JSON.readTree("{\"status\":\"refused\",\"caveat\":\"c\",\"reason\":\"large\"}");
            out.putNull(field);
            assertThat(FactResponseSchemaTest.matchesSchema(rule, out)).as(field).isFalse();
        }
    }

    @Test
    void realNormalEmptyPartialAndErrorPayloadsValidateInBothOriginAndReaderSchemas() throws Exception {
        try (Fixture fixture = fixture(root, 60, 1500, false, true)) {
            Map<String, Object> args = query(false);
            ObjectNode partial = (ObjectNode) JSON.readTree(fetch(fixture, args, "direct"));
            assertBoth(partial);
            assertThat(semanticBranches("find_unreferenced", partial)).containsExactly(0);
            args.put("kind", "nothing.matches");
            ObjectNode empty = (ObjectNode) fixture.seam().call("find_unreferenced", args);
            assertThat(empty.has("results")).isFalse();
            assertBoth(empty);
            args.put("mode", "invalid_mode");
            ObjectNode invalid = (ObjectNode) fixture.seam().call("find_unreferenced", args);
            assertThat(invalid.path("status").asText()).isEqualTo("find_unreferenced.invalid");
            assertBoth(invalid);
            assertThat(semanticBranches("find_unreferenced", invalid)).containsExactly(1);
        }
        FindUnreferencedTool unbound = new FindUnreferencedTool(new McpRetrievalFacade(new RetrievalService()));
        JsonNode notIndexed = JSON.readTree(ResponseJson.toJson(unbound.handle(Map.of("mode", "no_test"))));
        assertBoth(notIndexed);
        JsonNode normal = JSON.readTree(ResponseJson.toJson(page(1, 0, 0)));
        assertBoth(normal);
    }

    @ParameterizedTest
    @ValueSource(strings = {"first", "envelope", "inconsistent"})
    void everyRefusalVariantMatchesOnlyTheTypedRefusalAlternative(String reason) throws Exception {
        Map<String, Object> input = page(1, 0, 0);
        if (reason.equals("envelope")) input.put("caveat", "x".repeat(10000));
        else rows(input).getFirst().put("name", "x".repeat(10000));
        if (reason.equals("inconsistent")) input.put("totalMatched", -1);
        JsonNode out = bound(input, 4096);
        assertBoth(out);
        assertThat(semanticBranches("find_unreferenced", out)).containsExactly(2);
        assertThat(semanticBranches("read_cached_result", out)).containsExactly(2);
        assertCarrier("find_unreferenced", out, 0);
        assertCarrier("read_cached_result", out, 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"freshness", "provenance", "caveat", "totalMatched", "scopeEcho", "mode"})
    void smallerCarrierRequiredSetCannotMaskMissingSuccessHonesty(String field) throws Exception {
        ObjectNode page = (ObjectNode) bound(page(30, 10, 250), 8192);
        assertBoth(page);
        page.remove(field);
        assertThat(matches("find_unreferenced", page)).as(field).isFalse();
        assertThat(matches("read_cached_result", page)).as(field).isFalse();
        if (!field.equals("caveat")) assertCarrier("read_cached_result", page, 1);
    }

    @Test
    void wholeDefaultsAndRawNullableIdentityMetadataRemainTyped() throws Exception {
        Map<String, Object> input = page(30, 10, 250);
        JsonNode out = bound(input, 24000);
        assertThat(out.path("results").size()).isGreaterThanOrEqualTo(8);
        assertThat(out.has("resultsDefaults")).isTrue();
        assertBoth(out);
        ObjectNode wrong = ((ObjectNode) out).deepCopy();
        ((ObjectNode) wrong.path("resultsDefaults")).put("kind", 17);
        assertThat(matches("find_unreferenced", wrong)).isFalse();
        wrong = ((ObjectNode) out).deepCopy();
        ((ObjectNode) wrong.path("results").get(0)).put("artifactId", false);
        assertThat(matches("find_unreferenced", wrong)).isFalse();
        Map<String, Object> emptyMetadata = page(1, 0, 0);
        rows(emptyMetadata).getFirst().put("name", null);
        rows(emptyMetadata).getFirst().put("qualifiedName", "");
        rows(emptyMetadata).getFirst().put("module", null);
        assertBoth(JSON.readTree(ResponseJson.toJson(emptyMetadata)));
    }

    @Test
    void partialDisclosureTypesAndRequiredFieldsAreEnforced() throws Exception {
        ObjectNode good = (ObjectNode) bound(page(30, 10, 250), 8192);
        assertBoth(good);
        for (String field : List.of("mode", "producerRows", "returnedRows", "byteOmittedCount", "remainingMatches", "reason", "scope")) {
            ObjectNode bad = good.deepCopy(); ((ObjectNode) bad.path("delivery")).remove(field);
            assertThat(matches("find_unreferenced", bad)).as("missing delivery.%s", field).isFalse();
        }
        for (String field : List.of("totalMatched", "omittedCount")) {
            for (JsonNode invalid : List.<JsonNode>of(JSON.valueToTree(-1), JSON.valueToTree(1.5), JSON.valueToTree("1"), JSON.valueToTree(4294967301L))) {
                ObjectNode bad = good.deepCopy(); bad.set(field, invalid);
                assertThat(matches("find_unreferenced", bad)).as(field).isFalse();
            }
        }
        for (String field : List.of("truncated", "truncation")) {
            ObjectNode bad = good.deepCopy(); bad.remove(field);
            assertThat(matches("find_unreferenced", bad)).as("partial missing %s", field).isFalse();
        }
        ObjectNode bad = good.deepCopy(); ((ObjectNode) bad.path("delivery")).put("mode", "summary");
        assertThat(matches("find_unreferenced", bad)).isFalse();
    }

    @Test
    void refusalCannotGainRowsCursorOrLoseDisclosure() throws Exception {
        Map<String, Object> page = page(1, 0, 10000);
        ObjectNode good = (ObjectNode) bound(page, 4096);
        assertBoth(good);
        for (String field : List.of("results", "resultsDefaults", "nextCursor")) {
            ObjectNode bad = good.deepCopy(); bad.putNull(field);
            assertThat(matches("find_unreferenced", bad)).as(field).isFalse();
        }
        for (String field : List.of("caveat", "diagnostics", "truncated", "truncation")) {
            ObjectNode bad = good.deepCopy(); bad.remove(field);
            assertThat(matches("find_unreferenced", bad)).as(field).isFalse();
        }
        ObjectNode bad = good.deepCopy(); ((ObjectNode) bad.path("truncation")).put("reason", "empty");
        assertThat(matches("find_unreferenced", bad)).isFalse();
    }

    @Test
    void cachedSummaryIsTypedAndCannotHideAResumablePage() throws Exception {
        var f = UnreferencedCachedDeliveryTest.cached(page(30, 10, 250));
        ObjectNode summary = (ObjectNode) f.seam().call("read_cached_result", Map.of("resultHandle", f.handle(), "delivery", "summary"));
        assertThat(matches("read_cached_result", summary)).isTrue();
        assertThat(semanticBranches("read_cached_result", summary)).containsExactly(3);
        assertThat(matches("find_unreferenced", summary)).isFalse();
        assertCarrier("read_cached_result", summary, 1);
        for (String field : List.of("results", "resultsDefaults", "nextCursor")) {
            ObjectNode bad = summary.deepCopy(); bad.putNull(field);
            assertThat(matches("read_cached_result", bad)).as(field).isFalse();
        }
        ObjectNode bad = summary.deepCopy(); ((ObjectNode) bad.path("delivery")).put("resumable", true);
        assertThat(matches("read_cached_result", bad)).isFalse();
        bad = summary.deepCopy(); ((ObjectNode) bad.path("delivery")).remove("resumable");
        assertThat(matches("read_cached_result", bad)).isFalse();
        JsonNode projection = f.seam().call("read_cached_result", Map.of("resultHandle", f.handle(), "include", List.of("nextCursor")));
        assertThat(matches("read_cached_result", projection)).as("explicit projections remain a recorded queue14 schema residual").isFalse();
    }

    @Test
    void staleAndExpiredControlRepliesRemainSelectableAndTyped() throws Exception {
        for (String state : List.of("stale", "expired")) {
            var f = UnreferencedCachedDeliveryTest.cached(page(30, 10, 250));
            if (state.equals("stale")) f.seam().graphGen = "changed";
            else f.seam().clock.set(f.seam().cache.peek(f.handle()).orElseThrow().expiryMillis() + 1);
            JsonNode control = f.seam().call("read_cached_result", Map.of("resultHandle", f.handle()));
            assertThat(control.path("status").asText()).isEqualTo(state);
            assertThat(matches("read_cached_result", control)).isTrue();
            assertCarrier("read_cached_result", control, 0);
        }
    }

    @Test
    void sharedDefinitionsAndOriginPayloadAlternativesCannotDriftBetweenSchemas() {
        JsonNode origin = schema("find_unreferenced");
        JsonNode reader = schema("read_cached_result");
        assertThat(origin.path("oneOf").size()).isEqualTo(2);
        assertThat(reader.path("oneOf").size()).isEqualTo(3); // Feature 518: + the originating-payload branch
        assertThat(origin.path("$defs").size()).isGreaterThan(0);
        origin.path("$defs").fields().forEachRemaining(e -> assertThat(reader.path("$defs").path(e.getKey())).as(e.getKey()).isEqualTo(e.getValue()));
        JsonNode standard = origin.path("oneOf").get(0).path("oneOf");
        JsonNode cached = reader.path("oneOf").get(1).path("oneOf").get(0).path("oneOf");
        assertThat(standard.size()).isEqualTo(3); assertThat(cached.size()).isEqualTo(4);
        for (int i = 0; i < 3; i++) assertThat(cached.get(i)).isEqualTo(standard.get(i));
    }

    private static void assertBoth(JsonNode out) {
        assertThat(matches("find_unreferenced", out)).as("origin schema for %s", out.path("status")).isTrue();
        assertThat(matches("read_cached_result", out)).as("reader schema for %s", out.path("status")).isTrue();
    }
    private static void assertCarrier(String tool, JsonNode out, int expected) {
        Set<String> keys = new LinkedHashSet<>(); out.fieldNames().forEachRemaining(keys::add);
        assertThat(ServedSchemas.served().selectBranch(tool, keys).index()).isEqualTo(expected);
    }
    private static List<Integer> semanticBranches(String tool, JsonNode value) {
        ObjectNode root = (ObjectNode) schema(tool);
        int carrier = tool.equals("find_unreferenced") ? 0 : 1;
        JsonNode family = root.path("oneOf").path(carrier);
        if (tool.equals("read_cached_result")) family = family.path("oneOf").get(0);
        JsonNode variants = family.path("oneOf");
        List<Integer> selected = new ArrayList<>();
        for (int i = 0; i < variants.size(); i++) {
            ObjectNode only = root.deepCopy();
            ObjectNode common = ((ObjectNode) family).deepCopy();
            common.putArray("oneOf").add(variants.get(i));
            only.putArray("oneOf").add(common);
            if (FactResponseSchemaTest.matchesSchema(only, value)) selected.add(i);
        }
        return selected;
    }
}
