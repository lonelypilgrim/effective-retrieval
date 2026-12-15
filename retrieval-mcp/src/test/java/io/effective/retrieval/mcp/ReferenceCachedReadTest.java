package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.TestReferences;
import io.effective.retrieval.core.runtime.coverage.TestReferencePayload;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.madd.McpResultCache;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.effective.retrieval.mcp.RecommendationDeliverySafetyTest.*;
import static io.effective.retrieval.mcp.RecommendationResponseSchemaTest.matches;
import static org.assertj.core.api.Assertions.assertThat;

class ReferenceCachedReadTest {
    @TempDir Path root;

    static TestReferences references(int count) {
        var items = IntStream.range(0,count).mapToObj(i -> new TestReferences.Item(
                "java.class:p.Subject","java.class:b.C"+i,"b.C"+i,"java.class:b.C"+i,
                "reference-"+i,"test.junit.method:b.C"+i+"#test","checks/界/C"+i+".java",
                7+i,7+i,EvidencePrecision.EXACT_RANGE,"java-source","use:field",Confidence.INFERRED)).toList();
        return new TestReferences(items,false);
    }

    @ParameterizedTest
    @ValueSource(strings={"standard","full"})
    void allFourBoundariesThenRecoveryWithoutRerun(String mode) throws Exception {
        try (var fixture = fixture(root,0,0,50)) {
            var seam = new MaddSeamTestSupport();
            seam.artifactGen = GEN;
            seam.graphGen = GEN;
            var calls = new AtomicInteger();
            var query = query(fixture.ids());
            var original = fixture.tool().handle(query);
            var payload = new LinkedHashMap<>(original);
            payload.put("testReferences",TestReferencePayload.of(references(12)));
            String complete = ResponseJson.toJson(payload);
            String legacy = ResponseJson.toJson(original);
            int fullBytes = bytes(complete);
            int oldBytes = bytes(legacy);
            assertThat(oldBytes).isGreaterThan(4096);
            assertThat(fullBytes).isGreaterThan(oldBytes);
            assertThat(fullBytes).isGreaterThan(complete.length());
            assertThat(JSON.readTree(complete).at("/testReferences/itemsDefaults").isObject()).isTrue();
            seam.gateway.register(fixture.tool().descriptor(),args -> {
                calls.incrementAndGet();
                return payload;
            });
            query.put("deliveryPolicy","defer");
            var deferred = seam.call("recommend_tests",query);
            assertThat(deferred.path("status").asText()).isEqualTo("deferred");
            String handle = deferred.path("resultHandle").asText();
            var entry = seam.cache.peek(handle).orElseThrow();
            byte[] pristine = entry.compressedBytes().clone();
            assertThat(new String(McpResultCache.gunzip(pristine),StandardCharsets.UTF_8)).isEqualTo(complete);
            seam.clock.addAndGet(1000);
            var invalid = RecommendationCachedReadTest.frame(seam,Map.of("resultHandle",handle,
                    "delivery",mode,"maxResponseSize",oldBytes+0.1));
            assertThat(invalid.at("/error/code").asInt()).isEqualTo(-32602);
            assertThat(seam.cache.peek(handle).orElseThrow().expiryMillis()).isEqualTo(entry.expiryMillis());
            for (int limit : new int[]{fullBytes,fullBytes-1,oldBytes,oldBytes-1}) {
                String response = seam.callText("read_cached_result",Map.of("resultHandle",handle,
                        "delivery",mode,"maxResponseSize",limit));
                assertThat(bytes(response)).isLessThanOrEqualTo(limit);
                if (limit >= fullBytes) {
                    assertThat(response).isEqualTo(complete);
                } else if (limit >= oldBytes) {
                    assertThat(response).isEqualTo(legacy);
                    assertThat(JSON.readTree(response).has("testReferences")).isFalse();
                } else {
                    var refusal = JSON.readTree(response);
                    assertRefusal(refusal,"read_bound_too_small",50,0,0);
                    assertThat(refusal.path("recoveryHint").asText()).contains("same handle");
                    assertThat(refusal.has("testReferences")).isFalse();
                }
                assertThat(matches("read_cached_result",JSON.readTree(response))).isTrue();
                assertThat(seam.cache.peek(handle).orElseThrow().compressedBytes()).containsExactly(pristine);
            }
            assertThat(seam.callText("read_cached_result",Map.of("resultHandle",handle))).isEqualTo(complete);
            assertThat(calls).hasValue(1);
            assertThat(seam.cache.peek(handle).orElseThrow().expiryMillis()).isGreaterThan(entry.expiryMillis());
        }
    }

    @Test
    void emptyRecommendationsLoseOnlyTheOptionalSectionEvenWhenCountsAreCompactedAway() throws Exception {
        try (var fixture = fixture(root,0,0,0)) {
            var seam = new MaddSeamTestSupport();
            seam.artifactGen = GEN;
            seam.graphGen = GEN;
            var query = query(fixture.ids());
            var original = fixture.tool().handle(query);
            String legacy = ResponseJson.toJson(original);
            assertThat(JSON.readTree(legacy).path("totalDistinct").asInt(-1)).isZero();
            assertThat(JSON.readTree(legacy).has("countsByTier")).isFalse();
            var payload = new LinkedHashMap<>(original);
            payload.put("testReferences",TestReferencePayload.of(references(50)));
            String full = ResponseJson.toJson(payload);
            assertThat(bytes(full)).isGreaterThan(4096);
            assertThat(bytes(legacy)).isLessThan(4096);
            seam.gateway.register(fixture.tool().descriptor(),args -> payload);
            query.put("deliveryPolicy","defer");
            var response = seam.call("recommend_tests",query);
            String handle = response.path("resultHandle").asText();
            assertThat(handle).isNotBlank();
            var read = Map.<String,Object>of("resultHandle",handle,"maxResponseSize",4096);
            assertThat(seam.callText("read_cached_result",read)).isEqualTo(legacy);
            assertThat(seam.callText("read_cached_result",Map.of("resultHandle",handle))).isEqualTo(full);
        }
    }

    @Test
    void originatingAndReaderSchemasRequireWholeWitnessesAndCaveat() throws Exception {
        try (var f = fixture(root,0,0,1)) {
            var payload = new LinkedHashMap<>(f.tool().handle(query(f.ids())));
            for (int n : new int[]{1,8,12,50}) {
                payload.put("testReferences",TestReferencePayload.of(references(n)));
                var legal = JSON.readTree(ResponseJson.toJson(payload));
                for (String name : List.of("recommend_tests","read_cached_result")) {
                    assertThat(matches(name,legal)).as(name+" count "+n).isTrue();
                }
            }
            payload.put("testReferences",TestReferencePayload.of(references(1)));
            ObjectNode full = (ObjectNode) JSON.readTree(ResponseJson.toJson(payload));
            for (String field : List.of("items","caveat","partial")) {
                var invalid = full.deepCopy();
                ((ObjectNode) invalid.path("testReferences")).remove(field);
                assertRejected(invalid);
            }
            for (String field : List.of("sourcePath","linkId","sourceId","subjectId","testClass",
                    "testClassId","confidence","ownerId","precision","producer","reason","lineStart","lineEnd")) {
                var invalid = full.deepCopy();
                ((ObjectNode) invalid.at("/testReferences/items/0")).remove(field);
                assertRejected(invalid);
            }
            for (String field : List.of("precision","confidence")) {
                var invalid = full.deepCopy();
                ((ObjectNode) invalid.at("/testReferences/items/0")).put(field,"unsupported");
                assertRejected(invalid);
            }
            var partial = full.deepCopy();
            ((ObjectNode) partial.path("testReferences")).put("partial",true).remove("items");
            assertThat(matches("recommend_tests",partial)).isTrue();
            assertThat(matches("read_cached_result",partial)).isTrue();
        }
    }

    private void assertRejected(JsonNode invalid) {
        assertThat(matches("recommend_tests",invalid)).as("origin").isFalse();
        assertThat(matches("read_cached_result",invalid)).as("cached").isFalse();
    }
}
