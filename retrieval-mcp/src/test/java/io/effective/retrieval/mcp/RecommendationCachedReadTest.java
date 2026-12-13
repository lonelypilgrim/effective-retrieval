package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.RecommendationDeliverySafetyTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.mcp.madd.McpResultCache;
import io.effective.retrieval.mcp.tools.ReadCachedResultTool;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class RecommendationCachedReadTest {
    @TempDir Path root;

    @ParameterizedTest
    @ValueSource(strings = {"standard", "full"})
    void tightReadRefusesAndSameHandleRecoversExactCanonicalWithoutRerun(String delivery) throws Exception {
        try (var f = fixture(root, 0, 0, 50)) {
            Cached c = defer(f); var saved = c.seam.cache.peek(c.handle).orElseThrow();
            byte[] compressed = saved.compressedBytes().clone();
            String canonical = new String(McpResultCache.gunzip(compressed), StandardCharsets.UTF_8);
            assertThat(bytes(canonical)).isGreaterThan(4096).isLessThan(262144);
            c.seam.clock.addAndGet(1000);
            String text = c.seam.callText("read_cached_result", Map.of("resultHandle", c.handle,
                    "delivery", delivery, "maxResponseSize", 4096));
            JsonNode out = JSON.readTree(text);
            assertRefusal(out, "read_bound_too_small", 50, 0, 0);
            assertThat(bytes(text)).isLessThanOrEqualTo(4096);
            assertThat(out.path("delivery").path("canonicalReturnedTests").asInt(-1)).isEqualTo(50);
            assertThat(out.path("delivery").path("canonicalByteOmittedCount").asInt(-1)).isZero();
            assertThat(out.path("delivery").path("readWithheldTests").asInt(-1)).isEqualTo(50);
            assertThat(out.path("recoveryHint").asText()).contains("same handle");
            assertThat(c.seam.callText("read_cached_result", Map.of("resultHandle", c.handle))).isEqualTo(canonical);
            assertThat(c.seam.cache.peek(c.handle).orElseThrow().compressedBytes()).containsExactly(compressed);
            assertThat(c.seam.cache.peek(c.handle).orElseThrow().expiryMillis()).isGreaterThan(saved.expiryMillis());
            assertThat(c.calls.get()).isEqualTo(1);
        }
    }

    @ParameterizedTest
    @MethodSource("invalidBounds")
    void invalidFullBoundIsProtocolErrorBeforeTtlRenewal(Object bound) throws Exception {
        try (var f = fixture(root, 0, 0, 3)) {
            Cached c = defer(f); long expiry = c.seam.cache.peek(c.handle).orElseThrow().expiryMillis();
            c.seam.clock.addAndGet(1000);
            Map<String, Object> args = new LinkedHashMap<>(Map.of("resultHandle", c.handle));
            args.put("maxResponseSize", bound);
            JsonNode reply = frame(c.seam, args);
            assertThat(reply.path("error").path("code").asInt()).isEqualTo(-32602);
            assertThat(reply.path("error").path("message").asText()).startsWith("recommend_tests.invalid_read_bound");
            assertThat(c.seam.cache.peek(c.handle).orElseThrow().expiryMillis()).isEqualTo(expiry);
            assertThat(c.calls.get()).isEqualTo(1);
        }
    }
    static Stream<Object> invalidBounds() {
        return Stream.of(null, "4096", 0, -1, 1, 4095, 4096.5, 4294967301L, BigInteger.ONE.shiftLeft(80));
    }

    @ParameterizedTest
    @ValueSource(strings = {"expired", "binding", "artifact", "graph"})
    void cacheRejectionPrecedesBadBoundAndDoesNotTouchTtl(String state) throws Exception {
        try (var f = fixture(root, 0, 0, 3)) {
            Cached c = defer(f); long expiry = c.seam.cache.peek(c.handle).orElseThrow().expiryMillis();
            switch (state) {
                case "expired" -> c.seam.clock.set(expiry + 1);
                case "binding" -> c.seam.binding = "different";
                case "artifact" -> c.seam.artifactGen = "different";
                case "graph" -> c.seam.graphGen = "different";
                default -> throw new AssertionError(state);
            }
            JsonNode out = c.seam.call("read_cached_result", Map.of("resultHandle", c.handle, "maxResponseSize", 0.5));
            assertThat(out.path("status").asText()).isEqualTo(state.equals("expired") ? "expired" : "stale");
            assertThat(c.seam.cache.peek(c.handle).orElseThrow().expiryMillis()).isEqualTo(expiry);
            assertThat(c.calls.get()).isEqualTo(1);
        }
    }

    @Test
    void nonfiniteDirectOverridesAreRejected() throws Exception {
        try (var f = fixture(root, 0, 0, 3)) {
            Cached c = defer(f); ReadCachedResultTool tool = new ReadCachedResultTool(c.seam.context, c.seam.gateway.truncator());
            for (double value : new double[] {Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY})
                assertThatThrownBy(() -> tool.handle(Map.of("resultHandle", c.handle, "maxResponseSize", value)))
                        .isInstanceOf(IllegalArgumentException.class).hasMessageStartingWith("recommend_tests.invalid_read_bound");
        }
    }
    @Test
    void producerRefusalKeepsItsKnownOmissionsWhenASmallerReadAlsoRefuses() throws Exception {
        try (var f = fixture(root, 0, 49, 70)) {
            Cached c = defer(f);
            String canonical = c.seam.callText("read_cached_result", Map.of("resultHandle", c.handle));
            assertThat(bytes(canonical)).isGreaterThan(4096);
            assertRefusal(JSON.readTree(canonical), "envelope_too_large", 50, 49, 0);
            JsonNode producer = JSON.readTree(canonical);
            assertThat(producer.path("delivery").path("capOmittedCount").asInt()).isEqualTo(20);
            assertThat(producer.path("delivery").path("omittedFields").toString()).contains("packingEvidence");
            JsonNode read = c.seam.call("read_cached_result", Map.of("resultHandle", c.handle, "maxResponseSize", 4096));
            assertRefusal(read, "read_bound_too_small", 50, 49, 0);
            assertThat(read.path("delivery").path("canonicalReturnedTests").asInt(-1)).isZero();
            assertThat(read.path("delivery").path("canonicalByteOmittedCount").asInt(-1)).isEqualTo(50);
            assertThat(read.path("delivery").path("readWithheldTests").asInt(-1)).isZero();
            assertThat(read.path("delivery").path("omittedFields").toString()).contains("coverageGaps", "directEvidenceTests", "packingEvidence");
            assertThat(read.path("delivery").path("capOmittedCount").asInt()).isEqualTo(20);
            assertThat(c.seam.callText("read_cached_result", Map.of("resultHandle", c.handle))).isEqualTo(canonical);
            assertThat(c.calls.get()).isEqualTo(1);
        }
    }

    @Test
    void partialCanonicalSeparatesProducerByteLossReadWithholdingAndDomainCap() throws Exception {
        try (var f = pathFixture(root, 70, 1600)) {
            Cached c = defer(f); var entry = c.seam.cache.peek(c.handle).orElseThrow();
            byte[] saved = entry.compressedBytes().clone();
            String canonical = new String(McpResultCache.gunzip(saved), StandardCharsets.UTF_8);
            JsonNode original = JSON.readTree(canonical); int kept = original.path("totalDistinct").asInt();
            assertThat(kept).isBetween(1, 49);
            assertThat(original.path("delivery").path("materializedTests").asInt()).isEqualTo(50);
            assertThat(original.path("delivery").path("capOmittedCount").asInt()).isEqualTo(20);
            assertThat(original.path("delivery").path("byteOmittedCount").asInt()).isEqualTo(50 - kept);
            assertThat(original.path("omittedCount").asInt()).isEqualTo(70 - kept);
            JsonNode read = c.seam.call("read_cached_result", Map.of("resultHandle", c.handle, "maxResponseSize", 4096));
            assertRefusal(read, "read_bound_too_small", 50, 0, 0);
            JsonNode d = read.path("delivery");
            assertThat(d.path("capOmittedCount").asInt()).isEqualTo(20);
            assertThat(d.path("canonicalReturnedTests").asInt()).isEqualTo(kept);
            assertThat(d.path("canonicalByteOmittedCount").asInt()).isEqualTo(50 - kept);
            assertThat(d.path("readWithheldTests").asInt()).isEqualTo(kept);
            assertThat(d.path("byteOmittedCount").asInt()).isEqualTo(d.path("canonicalByteOmittedCount").asInt() + d.path("readWithheldTests").asInt());
            assertThat(d.path("materializedTests").asInt()).isEqualTo(d.path("returnedTests").asInt() + d.path("byteOmittedCount").asInt());
            assertThat(d.path("knownCountsByTier").path("call-evidence").asInt()).isEqualTo(50);
            assertThat(c.seam.callText("read_cached_result", Map.of("resultHandle", c.handle))).isEqualTo(canonical);
            assertThat(c.seam.cache.peek(c.handle).orElseThrow().compressedBytes()).containsExactly(saved);
            assertThat(c.calls.get()).isEqualTo(1);
        }
    }

    @ParameterizedTest
    @MethodSource("validBounds")
    void supportedIntegralNumericBoundsReturnWholeCanonicalOrTypedRefusal(Number bound) throws Exception {
        try (var f = fixture(root, 0, 0, 50)) {
            Cached c = defer(f); String canonical = c.seam.callText("read_cached_result", Map.of("resultHandle", c.handle));
            String text = c.seam.callText("read_cached_result", Map.of("resultHandle", c.handle, "maxResponseSize", bound));
            int effective = Math.min(bound.intValue(), 262144);
            assertThat(bytes(text)).isLessThanOrEqualTo(effective);
            if (bytes(canonical) <= effective) assertThat(text).isEqualTo(canonical);
            else assertRefusal(JSON.readTree(text), "read_bound_too_small", 50, 0, 0);
            assertThat(c.calls.get()).isEqualTo(1);
        }
    }
    static Stream<Number> validBounds() { return Stream.of(4096, 4096.0, 1e4, 262144, 262145, 400000, Integer.MAX_VALUE); }

    @Test
    void exactCanonicalByteBoundFitsAndOneByteLessRefuses() throws Exception {
        try (var f = fixture(root, 0, 0, 50)) {
            Cached c = defer(f); var entry = c.seam.cache.peek(c.handle).orElseThrow();
            String canonical = new String(McpResultCache.gunzip(entry.compressedBytes()), StandardCharsets.UTF_8);
            assertThat(bytes(canonical)).isGreaterThan(4096);
            assertThat(c.seam.callText("read_cached_result", Map.of("resultHandle", c.handle, "maxResponseSize", bytes(canonical)))).isEqualTo(canonical);
            JsonNode out = c.seam.call("read_cached_result", Map.of("resultHandle", c.handle, "maxResponseSize", bytes(canonical) - 1));
            assertRefusal(out, "read_bound_too_small", 50, 0, 0);
        }
    }

    @Test
    void wholeAndNestedDefaultsRecompactToTheExactStoredCanonicalBytes() throws Exception {
        List<io.effective.retrieval.core.api.model.Artifact> artifacts = new ArrayList<>();
        List<io.effective.retrieval.core.api.model.Link> links = new ArrayList<>(); List<String> ids = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            String id = "java.method:pkg.Target#work" + i + "()"; ids.add(id);
            artifacts.add(artifact(id, "java.method", "work" + i, "app/src/main/java/Target.java"));
        }
        for (int i = 0; i < 20; i++) {
            String test = testId(i); artifacts.add(artifact(test, "test.junit.method", "test" + i, "app/src/test/java/Tests.java"));
            for (String id : ids) links.add(link(test, id, "calls", io.effective.retrieval.core.api.model.Confidence.INFERRED));
        }
        try (var f = persist(root, artifacts, links, ids, List.of())) {
            Cached c = defer(f); byte[] saved = c.seam.cache.peek(c.handle).orElseThrow().compressedBytes().clone();
            String canonical = new String(McpResultCache.gunzip(saved), StandardCharsets.UTF_8);
            JsonNode tree = JSON.readTree(canonical);
            assertThat(tree.path("directEvidenceTestsDefaults").path("coversArtifacts").size()).isEqualTo(9);
            assertThat(tree.path("directEvidenceTestsDefaults").path("coversArtifactsDefaults").path("tier").asText()).isEqualTo("call-evidence");
            assertThat(RecommendationResponseSchemaTest.matches("recommend_tests", tree)).isTrue();
            assertThat(RecommendationResponseSchemaTest.matches("read_cached_result", tree)).isTrue();
            for (JsonNode row : rows(tree, "directEvidenceTests")) {
                assertThat(java.util.stream.StreamSupport.stream(row.path("coversArtifacts").spliterator(), false)
                        .map(cover -> cover.path("artifactId").asText()).toList()).containsExactlyElementsOf(ids);
                row.path("coversArtifacts").forEach(cover -> assertThat(cover.path("tier").asText()).isEqualTo("call-evidence"));
            }
            var broken = ((com.fasterxml.jackson.databind.node.ObjectNode) tree).deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode) broken.path("directEvidenceTestsDefaults").path("coversArtifactsDefaults")).put("tier", 7);
            assertThat(RecommendationResponseSchemaTest.matches("recommend_tests", broken)).isFalse();
            assertThat(RecommendationResponseSchemaTest.matches("read_cached_result", broken)).isFalse();
            assertThat(io.effective.retrieval.core.runtime.output.ResponseJson.toJson(JSON.convertValue(tree, Map.class))).isEqualTo(canonical);
            assertThat(c.seam.callText("read_cached_result", Map.of("resultHandle", c.handle))).isEqualTo(canonical);
            assertThat(c.seam.cache.peek(c.handle).orElseThrow().compressedBytes()).containsExactly(saved);
            assertThat(c.calls.get()).isEqualTo(1);
        }
    }

    @Test
    void summaryAndExplicitIncludePreserveTheirExistingOverridePolicy() throws Exception {
        try (var f = fixture(root, 0, 0, 3)) {
            Cached c = defer(f);
            String canonical = c.seam.callText("read_cached_result", Map.of("resultHandle", c.handle));
            String summary = c.seam.callText("read_cached_result", Map.of("resultHandle", c.handle, "delivery", "summary", "maxResponseSize", 0.5));
            assertThat(summary).isEqualTo(canonical);
            JsonNode slice = c.seam.call("read_cached_result", Map.of("resultHandle", c.handle, "include", List.of("status"), "maxResponseSize", 0.5));
            assertThat(slice).isEqualTo(JSON.readTree("{\"status\":\"ok\"}"));
            assertThat(c.calls.get()).isEqualTo(1);
        }
    }

    static Fixture pathFixture(Path root, int count, int padding) throws Exception {
        return RecommendationDeliverySafetyTest.pathFixture(root, count, padding);
    }

    @Test
    void unknownCanonicalKnowledgeIsAbsentRatherThanInventedByTheReadRefusal() throws Exception {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("status", "recommend_tests.delivery_refused"); source.put("caveat", io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult.CAVEAT);
        source.put("recoveryHint", "Inspect the original query"); source.put("changeSet", List.of("x".repeat(12000)));
        source.put("radiusTruncated", false); source.put("radiusOmittedCount", 0);
        source.put("delivery", Map.of("reason", "inconsistent_result", "returnedTests", 0,
                "capOmittedCount", 0, "coverageGapCount", 0, "recallDiagnosticCount", 0,
                "scope", io.effective.retrieval.core.runtime.recommendtests.RecommendationPayload.SCOPE,
                "omittedFields", List.of("materializedTests", "byteOmittedCount", "knownCountsByTier")));
        Cached c = canonicalFixture(source);
        JsonNode response = frame(c.seam, Map.of("resultHandle", c.handle, "maxResponseSize", 4096));
        assertThat(response.has("error")).as(response.toString()).isFalse();
        JsonNode read = McpEntrypointFixture.toolCallContent(response);
        JsonNode d = read.path("delivery");
        assertThat(d.path("reason").asText()).isEqualTo("read_bound_too_small");
        assertThat(d.path("returnedTests").asInt(-1)).isZero();
        for (String field : List.of("materializedTests", "byteOmittedCount", "knownCountsByTier", "canonicalReturnedTests",
                "canonicalByteOmittedCount", "readWithheldTests")) {
            assertThat(d.has(field)).as(field).isFalse(); assertThat(d.path("omittedFields").toString()).contains(field);
        }
        assertThat(RecommendationResponseSchemaTest.matches("recommend_tests", read)).isTrue();
        assertThat(RecommendationResponseSchemaTest.matches("read_cached_result", read)).isTrue();
        assertThat(c.seam.callText("read_cached_result", Map.of("resultHandle", c.handle)))
                .isEqualTo(io.effective.retrieval.core.runtime.output.ResponseJson.toJson(source));
        assertThat(c.calls.get()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"totalDistinct", "countsByTier", "defaultTier"})
    void corruptedCanonicalCountersOrDefaultsCannotFabricateKnownCounts(String defect) throws Exception {
        Map<String, Object> raw = expectedComplete("target", 20);
        raw.put("changeSet", List.of("x".repeat(12000)));
        @SuppressWarnings("unchecked") Map<String, Object> source = JSON.convertValue(
                JSON.readTree(io.effective.retrieval.core.runtime.output.ResponseJson.toJson(raw)), Map.class);
        if (defect.equals("totalDistinct")) source.put("totalDistinct", -1);
        else if (defect.equals("countsByTier")) source.put("countsByTier", Map.of("call-evidence", 21));
        else {
            @SuppressWarnings("unchecked") Map<String, Object> defaults = (Map<String, Object>) source.get("directEvidenceTestsDefaults");
            defaults.put("tier", 7);
        }
        Cached c = canonicalFixture(source);
        JsonNode read = c.seam.call("read_cached_result", Map.of("resultHandle", c.handle, "maxResponseSize", 4096));
        assertThat(read.path("status").asText()).isEqualTo("recommend_tests.delivery_refused");
        assertThat(read.path("delivery").has("materializedTests")).isFalse();
        assertThat(read.path("delivery").has("knownCountsByTier")).isFalse();
        assertThat(read.path("delivery").path("omittedFields").toString()).contains("materializedTests");
        assertThat(c.calls.get()).isEqualTo(1);
    }

    /** Deliberately injected canonical fault carrier; real producer evidence is covered by the persisted fixtures. */
    static Cached canonicalFixture(Map<String, Object> payload) throws Exception {
        MaddSeamTestSupport seam = new MaddSeamTestSupport(); AtomicInteger calls = new AtomicInteger();
        seam.register("recommend_tests", 262144, args -> { calls.incrementAndGet(); return payload; });
        JsonNode out = seam.call("recommend_tests", Map.of("artifactIds", List.of("fixture"), "deliveryPolicy", "defer"));
        assertThat(out.path("status").asText()).isEqualTo("deferred");
        return new Cached(seam, out.path("resultHandle").asText(), calls);
    }

    @ParameterizedTest
    @ValueSource(strings = {"complete", "partial", "refusal"})
    void actualDirectMcpAndCachedCanonicalAreByteIdenticalForEveryDeliveryOutcome(String kind) throws Exception {
        try (Fixture f = kind.equals("partial") ? pathFixture(root, 70, 1600)
                : fixture(root, kind.equals("complete") ? 3000 : 0, kind.equals("refusal") ? 49 : 0, 50)) {
            Cached c = defer(f); byte[] stored = c.seam.cache.peek(c.handle).orElseThrow().compressedBytes().clone();
            String canonical = new String(McpResultCache.gunzip(stored), StandardCharsets.UTF_8);
            Map<String, Object> query = query(f.ids()); query.put("deliveryPolicy", "direct");
            String direct = c.seam.callText("recommend_tests", query);
            assertThat(direct).isEqualTo(canonical);
            assertThat(bytes(direct)).isLessThanOrEqualTo(262144);
            assertThat(JSON.readTree(direct).has("truncation")).isFalse();
            assertThat(RecommendationResponseSchemaTest.matches("recommend_tests", JSON.readTree(direct))).isTrue();
            assertThat(c.seam.callText("read_cached_result", Map.of("resultHandle", c.handle, "delivery", "full"))).isEqualTo(canonical);
            assertThat(c.seam.cache.peek(c.handle).orElseThrow().compressedBytes()).containsExactly(stored);
            assertThat(c.calls.get()).isEqualTo(2); // One deferred query and one explicit new direct query; reads never rerun it.
        }
    }

    static Cached defer(Fixture f) throws Exception {
        MaddSeamTestSupport seam = new MaddSeamTestSupport(); seam.artifactGen = GEN; seam.graphGen = GEN;
        AtomicInteger calls = new AtomicInteger();
        seam.gateway.register(f.tool().descriptor(), args -> { calls.incrementAndGet(); return f.tool().handle(args); });
        Map<String, Object> query = query(f.ids()); query.put("deliveryPolicy", "defer");
        JsonNode out = seam.call("recommend_tests", query);
        assertThat(out.path("status").asText()).isEqualTo("deferred");
        return new Cached(seam, out.path("resultHandle").asText(), calls);
    }
    static JsonNode frame(MaddSeamTestSupport seam, Map<String, Object> args) throws Exception {
        String body = JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", "bounds", "method", "tools/call",
                "params", Map.of("name", "read_cached_result", "arguments", args)));
        var invocation = McpEntrypointFixture.invoke(seam.gateway, McpEntrypointFixture.frame(body));
        return McpEntrypointFixture.responses(invocation.stdout()).getFirst();
    }
    record Cached(MaddSeamTestSupport seam, String handle, AtomicInteger calls) { }
}
