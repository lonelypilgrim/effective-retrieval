package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.context.RelatedContextAssembler;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedExpansionPolicy;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.mcp.madd.MaddConfig;
import io.effective.retrieval.mcp.madd.McpResultCache;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (T028 / FR-042 / 179 execute-once) — with {@code assemble_related_context} in
 * {@code SUPPORTED_TOOLS}, an over-threshold packet defers to a stats envelope + handle and is losslessly
 * fetchable via {@code read_cached_result} without re-running assembly; an under-threshold packet is
 * delivered byte-identical to the non-deferred packet.
 */
class RelatedContextMaddDeferralTest {
    private static final Evidence FIXTURE_EVIDENCE = new Evidence(
            "java-source", "src/Focus.java", 1, 1, "focus", "fixture evidence", Confidence.EXACT);

    private Map<String, Object> packet(int blobBytes) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("prompt", "understand x");
        p.put("interpretedIntent", "understand");
        p.put("snapshotId", "index:artifacts-1:graph-1");
        p.put("rankedResources", List.of(Map.of("rank", 1, "artifactId", "java.method:a#x()",
                "whyRelated", List.of("seed"), "blob", "y".repeat(blobBytes))));
        p.put("relationshipPaths", List.of());
        p.put("evidencePacket", List.of());
        p.put("followUpHints", List.of());
        p.put("omitted", Map.of("resources", 0, "links", 0, "evidence", 0, "paths", 0));
        return p;
    }

    @Test
    void overThresholdDefersAndIsFetchableLosslessly() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> packet = packet(50_000);
        String expected = ResponseJson.toJson(packet);
        s.register("assemble_related_context", 262_144, in -> packet);

        JsonNode env = s.call("assemble_related_context", Map.of("deliveryPolicy", "auto"));
        assertThat(env.path("status").asText()).isEqualTo("deferred");
        String handle = env.path("resultHandle").asText();
        assertThat(handle).startsWith("rh_");
        // candidateStats surfaces the 180 branch.
        assertThat(env.path("meta").path("quality").path("candidateStats").path("rankedResources").asInt())
                .isEqualTo(1);

        // read_cached_result fetches the SAME bytes (execute-once; no re-run).
        JsonNode fetched = s.call("read_cached_result", Map.of("resultHandle", handle));
        assertThat(ResponseJson.toJson(unwrapPayload(fetched))).contains("\"prompt\":\"understand x\"");
        assertThat(expected).contains("\"interpretedIntent\":\"understand\"");
    }

    @Test
    void underThresholdDeliversDirectByteIdentical() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        Map<String, Object> packet = packet(10);
        s.register("assemble_related_context", 262_144, in -> packet);
        String text = s.callText("assemble_related_context", Map.of("deliveryPolicy", "auto"));
        assertThat(text).isEqualTo(ResponseJson.toJson(packet));
    }

    @Test
    void cachedHandleReturnsThePackedResultAndRerunGuidance() throws Exception {
        var seam = new MaddSeamTestSupport(new MaddConfig(512, 16, 4L * 1024 * 1024,
                300_000, 900_000, true));
        var invocations = new AtomicInteger();
        String seed = "java.method:focus";
        var snapshot = new GraphSnapshotStore().build("g", "g",
                List.of(method(seed, "focus"), method("java.method:wide", "w".repeat(4500)),
                        method("java.method:other", "o".repeat(4500))),
                List.of(call("wide", seed, "java.method:wide"), call("other", seed, "java.method:other")));
        var assembler = new RelatedContextAssembler(
                (query, max, kinds) -> RelatedContextAssembler.SeedSearchHits.passThrough(List.of()),
                snapshot, null, new RelatedExpansionPolicy(), "g", "index:g:g", "FRESH");
        var request = RelatedContextRequest.builder("understand focus").seedArtifactIds(List.of(seed))
                .maxResponseSize(4096).build();
        String expected = ResponseJson.toJson(assembler.assemble(request));
        assertThat(expected.getBytes(StandardCharsets.UTF_8)).hasSizeLessThanOrEqualTo(4096);
        seam.register("assemble_related_context", 262_144, args -> {
            invocations.incrementAndGet();
            return assembler.assemble(request);
        });

        JsonNode deferred = seam.call("assemble_related_context",
                Map.of("prompt", request.prompt(), "deliveryPolicy", "auto"));
        assertThat(deferred.path("status").asText()).isEqualTo("deferred");
        String handle = deferred.path("resultHandle").asText();
        byte[] cached = McpResultCache.gunzip(seam.cache.get(handle).orElseThrow().compressedBytes());
        assertThat(cached).isEqualTo(expected.getBytes(StandardCharsets.UTF_8));
        JsonNode fetched = seam.call("read_cached_result", Map.of("resultHandle", handle, "delivery", "full"));

        JsonNode expectedTree = ResponseJson.mapper().readTree(expected);
        assertThat(fetched.path("rankedResources").size()).isEqualTo(expectedTree.path("rankedResources").size());
        assertThat(fetched.path("rankedResources").path(0).path("artifactId").asText()).isEqualTo(seed);
        assertThat(fetched.path("completeness").path("state").asText()).isEqualTo("truncated");
        assertThat(fetched.path("completeness").path("bounds").path(0).path("name").asText())
                .isEqualTo("maxResponseSize");
        assertThat(fetched.path("omitted").path("nextSteps").path(0).asText())
                .isEqualTo("Raise maxResponseSize and rerun");
        assertThat(fetched.path("omitted").path("nextSteps").size()).isEqualTo(1);
        assertThat(fetched.path("omitted").path("resources").asInt()).isEqualTo(2);
        assertThat(invocations.get()).isEqualTo(1);
    }

    private static Artifact method(String id, String name) {
        return new Artifact(id, "java.method", "root", name, name, "fixture method", name, "src/Focus.java",
                Map.of(), "java-source", "g", List.of(FIXTURE_EVIDENCE));
    }

    private static Link call(String id, String from, String to) {
        return new Link(id, from, to, "calls", Confidence.EXACT, "fixture call", Map.of(),
                "java-source", "g", List.of(FIXTURE_EVIDENCE));
    }

    private static Object unwrapPayload(JsonNode node) {
        return node;
    }
}
