package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.madd.ResultStats;
import io.effective.retrieval.mcp.madd.ResultStatsExtractor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Feature 193 (FR-031/SC-005 — T057) — the MADD seam for {@code explain_stack_trace} through the
 * REAL {@code callTool} byte seam: a GENUINELY &gt;32,768-byte response auto-defers (M1 — auto is ON
 * by default per 187), {@code read_cached_result} serves the exact cached bytes with no handler
 * re-run, the {@code frames} section slices losslessly, and the PC3 stats-extractor branch emits the
 * exact pinned map for resolved AND honest-empty payloads.
 */
class ExplainStackTraceMaddSeamTest {

    /** A realistic resolved-trace payload shape, sized genuinely over the 32,768 B threshold. */
    private static Map<String, Object> overThresholdPayload(int frameCount) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "ok");
        payload.put("generationId", "art-gen-1");
        payload.put("graphGenerationId", "graph-gen-1");
        payload.put("freshness", "FRESH");
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("index", 0);
        section.put("headerType", "java.lang.RuntimeException");
        section.put("depth", 0);
        section.put("frameIndexes", java.util.stream.IntStream.range(0, frameCount).boxed().toList());
        payload.put("exceptionChain", List.of(section));
        List<Map<String, Object>> frames = new ArrayList<>();
        for (int i = 0; i < frameCount; i++) {
            Map<String, Object> frame = new LinkedHashMap<>();
            frame.put("frameIndex", i);
            frame.put("rawLine", "\tat com.acme.pkg" + i + ".VeryLongServiceClassName" + i
                    + ".someBusinessMethodName" + i + "(VeryLongServiceClassName" + i + ".java:" + (i + 10) + ")");
            frame.put("sectionIndex", 0);
            frame.put("classFqn", "com.acme.pkg" + i + ".VeryLongServiceClassName" + i);
            frame.put("member", "someBusinessMethodName" + i);
            frame.put("memberKind", "method");
            frame.put("line", i + 10);
            frame.put("status", i % 3 == 0 ? "exact" : (i % 3 == 1 ? "unmapped" : "class_only"));
            frame.put("confidence", i % 3 == 0 ? "EXACT" : "HEURISTIC");
            if (i % 3 == 1) {
                frame.put("unmappedReason", "third_party");
            }
            frames.add(frame);
        }
        payload.put("frames", frames);
        Map<String, Object> recommendation = new LinkedHashMap<>();
        recommendation.put("status", "resolved");
        recommendation.put("frameIndex", 0);
        recommendation.put("reason", "Topmost exact-resolved project frame of the primary exception (section 0).");
        payload.put("recommendation", recommendation);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("jdk", 0);
        summary.put("third_party", frameCount / 3);
        summary.put("synthetic", 0);
        summary.put("not_indexed", 0);
        summary.put("total", frameCount / 3);
        payload.put("unmappedSummary", summary);
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("inputLines", frameCount + 1);
        stats.put("parsedFrames", frameCount);
        stats.put("sections", 1);
        stats.put("elisions", 0);
        stats.put("unparsedLines", 0);
        payload.put("parseStats", stats);
        return payload;
    }

    @Test
    void overThresholdResponseGenuinelyAutoDefersAndFullFetchIsByteLossless() throws Exception {
        MaddSeamTestSupport support = new MaddSeamTestSupport();
        AtomicInteger runs = new AtomicInteger();
        Map<String, Object> payload = overThresholdPayload(200);
        String canonicalBytes = ResponseJson.toJson(payload);
        assertThat(canonicalBytes.getBytes(StandardCharsets.UTF_8).length)
                .as("fixture must GENUINELY exceed the 32,768 B auto-defer threshold (M1)")
                .isGreaterThan(32_768);
        support.register("explain_stack_trace",
                io.effective.retrieval.mcp.tools.ExplainStackTraceTool.MAX_RESPONSE_SIZE, in -> {
                    runs.incrementAndGet();
                    return payload;
                });

        // NO explicit deliveryPolicy: auto-deferral is the DEFAULT (187).
        JsonNode envelope = support.call("explain_stack_trace", Map.of("stackTrace", "x"));

        assertThat(envelope.path("status").asText()).isEqualTo("deferred");
        assertThat(envelope.path("resultHandle").asText()).isNotBlank();
        assertThat(envelope.path("meta").path("tool").asText()).isEqualTo("explain_stack_trace");
        // The envelope carries NO result data (frames stay behind the handle).
        assertThat(envelope.has("frames")).isFalse();
        // PC3 candidateStats surface in meta.quality.candidateStats with the pinned key order.
        JsonNode candidateStats = envelope.path("meta").path("quality").path("candidateStats");
        assertThat(candidateStats.path("frames").asInt()).isEqualTo(200);
        assertThat(candidateStats.path("sections").asInt()).isEqualTo(1);
        assertThat(candidateStats.path("exact").asInt()).isEqualTo(67);
        assertThat(candidateStats.path("ambiguousOverload").asInt()).isEqualTo(0);
        assertThat(candidateStats.path("classOnly").asInt()).isEqualTo(66);
        assertThat(candidateStats.path("unmapped").asInt()).isEqualTo(67);
        assertThat(candidateStats.path("recommendation").asText()).isEqualTo("resolved");

        // Full fetch returns the EXACT canonical bytes; the handler is NOT re-run (179 FR-016).
        String handle = envelope.path("resultHandle").asText();
        String full = support.callText("read_cached_result", Map.of("resultHandle", handle));
        assertThat(full).isEqualTo(canonicalBytes);
        assertThat(runs.get()).isEqualTo(1);
    }

    @Test
    void framesSectionSliceIsLosslessAndDropsEveryOtherSection() throws Exception {
        MaddSeamTestSupport support = new MaddSeamTestSupport();
        Map<String, Object> payload = overThresholdPayload(200);
        support.register("explain_stack_trace",
                io.effective.retrieval.mcp.tools.ExplainStackTraceTool.MAX_RESPONSE_SIZE, in -> payload);
        JsonNode envelope = support.call("explain_stack_trace", Map.of("stackTrace", "x"));
        String handle = envelope.path("resultHandle").asText();

        JsonNode slice = support.call("read_cached_result",
                Map.of("resultHandle", handle, "include", List.of("frames")));

        List<String> keys = new ArrayList<>();
        slice.fieldNames().forEachRemaining(keys::add);
        // Feature 407 (T026): a slice carries the included key's hoisted `<key>Defaults` block with it,
        // because the frames rows are unreadable without it once the hoister has lifted their shared keys.
        assertThat(keys).containsExactly("frames", "framesDefaults");
        // Lossless: the sliced frames AND their defaults equal the canonical payload's nodes exactly.
        JsonNode canonical = ResponseJson.mapper().readTree(ResponseJson.toJson(payload));
        assertThat(canonical.has("framesDefaults")).as("precondition: the canonical page hoists frames").isTrue();
        assertThat(slice.path("frames")).isEqualTo(canonical.path("frames"));
        assertThat(slice.path("framesDefaults")).isEqualTo(canonical.path("framesDefaults"));
    }

    @Test
    void statsExtractorBranchEmitsTheExactPinnedMapForResolvedAndHonestEmptyPayloads()
            throws Exception {
        // PC3 exactness: assert the WHOLE candidateStats map (keys AND values AND order), resolved case.
        JsonNode resolved = ResponseJson.mapper()
                .readTree(ResponseJson.toJson(overThresholdPayload(3)));
        ResultStats stats = ResultStatsExtractor.extract("explain_stack_trace", resolved);
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("frames", 3);
        expected.put("sections", 1);
        expected.put("exact", 1);
        expected.put("ambiguousOverload", 0);
        expected.put("classOnly", 1);
        expected.put("unmapped", 1);
        expected.put("recommendation", "resolved");
        assertThat(stats.candidateStats()).containsExactlyEntriesOf(expected);

        // Honest-empty case (zero frames): status-count keys are OMITTED, never zero-stuffed (179 FR-021).
        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("status", "ok");
        empty.put("exceptionChain", List.of());
        empty.put("frames", List.of());
        Map<String, Object> recommendation = new LinkedHashMap<>();
        recommendation.put("status", "no_project_frame_resolved");
        recommendation.put("reason", "r");
        empty.put("recommendation", recommendation);
        JsonNode emptyTree = ResponseJson.mapper().valueToTree(empty);
        ResultStats emptyStats = ResultStatsExtractor.extract("explain_stack_trace", emptyTree);
        Map<String, Object> expectedEmpty = new LinkedHashMap<>();
        expectedEmpty.put("frames", 0);
        expectedEmpty.put("sections", 0);
        expectedEmpty.put("recommendation", "no_project_frame_resolved");
        assertThat(emptyStats.candidateStats()).containsExactlyEntriesOf(expectedEmpty);
    }

    @Test
    void summaryDeliveryFromTheCacheIsServedWithoutReRunningTheHandler() throws Exception {
        // SC-005: read_cached_result also serves a SUMMARY delivery from the cached entry.
        MaddSeamTestSupport support = new MaddSeamTestSupport();
        AtomicInteger runs = new AtomicInteger();
        Map<String, Object> payload = overThresholdPayload(200);
        support.register("explain_stack_trace",
                io.effective.retrieval.mcp.tools.ExplainStackTraceTool.MAX_RESPONSE_SIZE, in -> {
                    runs.incrementAndGet();
                    return payload;
                });
        JsonNode envelope = support.call("explain_stack_trace", Map.of("stackTrace", "x"));
        String handle = envelope.path("resultHandle").asText();

        JsonNode summary = support.call("read_cached_result",
                Map.of("resultHandle", handle, "delivery", "summary"));

        // The summary is a real response (not an error envelope) and the handler never re-ran.
        assertThat(summary.path("error").isMissingNode()).isTrue();
        assertThat(runs.get()).isEqualTo(1);
    }

    @Test
    void underThresholdResponseIsDeliveredDirectWithIdenticalBytes() throws Exception {
        // PC4 counterpart: a small payload must NOT defer — the direct branch is served verbatim.
        MaddSeamTestSupport support = new MaddSeamTestSupport();
        Map<String, Object> payload = overThresholdPayload(3);
        String canonical = ResponseJson.toJson(payload);
        assertThat(canonical.getBytes(StandardCharsets.UTF_8).length).isLessThan(32_768);
        support.register("explain_stack_trace",
                io.effective.retrieval.mcp.tools.ExplainStackTraceTool.MAX_RESPONSE_SIZE, in -> payload);

        String served = support.callText("explain_stack_trace", Map.of("stackTrace", "x"));

        assertThat(served).isEqualTo(canonical);
        JsonNode tree = ResponseJson.mapper().readTree(served);
        assertThat(tree.path("status").asText()).isEqualTo("ok"); // never "deferred" on direct.
        assertThat(tree.path("frames")).hasSize(3);
    }
}
