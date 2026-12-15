package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.ImpactRowCarrierTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Complete cursor walks through the real graph, cache, gateway, and serialized MCP seam. */
class ImpactOversizedPageChainTest {
    private static final int DIRECT_BOUND = 65_536;
    private static final int READER_BOUND = 262_144;
    @TempDir Path projectRoot;

    @ParameterizedTest
    @ValueSource(strings = {"direct-terminal", "direct-intermediate", "auto-default", "auto-double-trim"})
    void everyDependentIsDeliveredExactlyOnceAcrossAllTransportPages(String mode) throws Exception {
        boolean doubleTrim = mode.equals("auto-double-trim");
        int total = doubleTrim ? 1001 : mode.equals("direct-terminal") ? 400 : 401;
        int requested = doubleTrim ? 1000 : 400;
        Fixture fixture = indexed(total, doubleTrim ? 600 : 400);
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(fixture.service()));
        AtomicInteger executions = new AtomicInteger();
        MaddSeamTestSupport served = served(tool, executions);
        Map<String, Object> args = arguments(requested, mode.startsWith("auto") ? "auto" : "direct");
        List<String> collected = new ArrayList<>();
        List<Map<String, Object>> expanded = new ArrayList<>();
        int pages = 0;
        int trimmed = 0;
        while (true) {
            assertThat(++pages).as("cursor walk must terminate").isLessThan(100);
            JsonNode canonical = wire(ImpactTool.toPayload(tool.handle(args), null));
            int originalRows = canonical.path("impacted").size();
            int originalBytes = JSON.writeValueAsBytes(canonical).length;
            String raw = served.callText("impact", args);
            JsonNode result = JSON.readTree(raw);
            boolean cached = result.has("resultHandle");
            int bound = DIRECT_BOUND;
            if (cached) {
                Map<String, Object> read = new LinkedHashMap<>();
                read.put("resultHandle", result.path("resultHandle").asText());
                if (doubleTrim) read.put("maxResponseSize", 400_000);
                raw = served.callText("read_cached_result", read);
                result = JSON.readTree(raw);
                bound = doubleTrim ? READER_BOUND : DIRECT_BOUND;
                assertThat(served.callText("read_cached_result", read)).isEqualTo(raw);
                assertThat(executions.get()).as("cache reads must never execute impact").isEqualTo(pages);
            }
            assertThat(raw.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(bound);
            int kept = result.path("impacted").size();
            assertThat(kept).as("each page advances by at least one dependent").isPositive();
            assertThat(ids(result)).isEqualTo(fixture.expectedIds().subList(collected.size(), collected.size() + kept));
            assertThat(expand(result)).isEqualTo(expand(canonical).subList(0, kept));
            assertThat(result.path("freshnessState").asText()).isEqualTo("CURRENT");
            assertThat(result.path("pageInfo").path("returned").asInt()).isEqualTo(kept);
            assertThat(result.path("pageInfo").path("total").asInt()).isEqualTo(total);
            assertThat(result.path("pageInfo").path("omittedCount").asInt()).isEqualTo(total - collected.size() - kept);
            assertThat(result.path("impactedKindHistogram")).isEqualTo(canonical.path("impactedKindHistogram"));
            if (result.has("truncation")) {
                trimmed++;
                assertBytes(result, bound);
                assertThat(result.path("truncation").path("measuredOriginalSize").asInt()).isEqualTo(originalBytes);
                assertThat(result.path("truncation").path("droppedResults").asInt()).isEqualTo(originalRows - kept);
                assertThat(codes(result).stream().filter(CODE::equals).count()).isEqualTo(1);
                assertThat(result.path("completeness").path("state").asText()).isEqualTo("truncated");
                assertThat(result.path("followUpHints").get(0).path("suggestedParameters"))
                        .isEqualTo(JSON.valueToTree(Map.of("cursor", cursor(collected.size() + kept))));
                if (doubleTrim && pages == 1) {
                    assertThat(originalBytes).as("both the 400k inner and 262k outer limits must trim").isGreaterThan(400_000);
                    assertThat(result.path("truncation").path("maxResponseSize").asInt()).isEqualTo(READER_BOUND);
                }
            }
            collected.addAll(ids(result));
            expanded.addAll(expand(result));
            boolean more = result.path("pageInfo").path("hasMore").asBoolean();
            assertThat(more).isEqualTo(collected.size() < total);
            if (!more) {
                assertThat(result.has("continuation")).isFalse();
                break;
            }
            String next = result.path("pageInfo").path("cursor").asText();
            assertThat(next).isEqualTo(cursor(collected.size()));
            assertThat(result.path("continuation").path("cursor").asText()).isEqualTo(next);
            assertThat(result.path("continuation").path("offset").asInt()).isEqualTo(collected.size());
            args.put("cursor", next); // Preserve all original controls, including depth and page size.
        }
        assertThat(trimmed).isPositive();
        assertThat(pages).isGreaterThan(1);
        assertThat(collected).containsExactlyElementsOf(fixture.expectedIds()).doesNotHaveDuplicates();
        assertThat(collected).doesNotContain(fixture.deepId());
        assertThat(expanded).allSatisfy(row -> {
            assertThat(row.get("confidence")).isEqualTo("EXACT");
            assertThat(row.get("hopDistance")).isEqualTo(1);
            assertThat(row.get("linkType")).isEqualTo("calls");
            assertThat(row.get("location")).isInstanceOf(Map.class);
        });
        assertThat(executions.get()).isEqualTo(pages);
    }

    @ParameterizedTest
    @ValueSource(strings = {"direct", "defer"})
    void multiOriginTerminalPageCutResumesAtActualDeliveredOffset(String policy) throws Exception {
        Fixture fixture = indexed(320, 400);
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(fixture.service()));
        var executions = new AtomicInteger();
        var served = served(tool, executions);
        var args = arguments(400, policy);
        args.remove("artifactId");
        args.put("artifactIds", List.of(ORIGIN, "java.method:missing#id()"));
        JsonNode original = wire(ImpactTool.toPayload(tool.handle(args)));
        assertThat(original.has("continuation")).isFalse();
        var expected = expand(original);
        assertThat(expected).hasSize(320);
        String digest = original.path("cursorFingerprint").asText();
        assertThat(digest).matches("[0-9a-f]{64}");
        int offset = 0;
        int pages = 0;
        String previous = null;
        do {
            assertThat(++pages).isLessThan(12);
            String text = served.callText("impact", args);
            if (policy.equals("defer")) {
                String handle = JSON.readTree(text).path("resultHandle").asText();
                assertThat(handle).isNotBlank();
                var read = Map.<String, Object>of("resultHandle", handle, "maxResponseSize", DIRECT_BOUND);
                text = served.callText("read_cached_result", read);
                assertThat(served.callText("read_cached_result", read)).isEqualTo(text);
            }
            assertThat(text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(DIRECT_BOUND);
            var part = JSON.readTree(text);
            assertThat(part.path("cursorFingerprint").asText()).isEqualTo(digest);
            var rows = expand(part);
            assertThat(rows).isNotEmpty().isEqualTo(expected.subList(offset, offset + rows.size()));
            offset += rows.size();
            if (offset == expected.size()) {
                assertThat(part.has("continuation")).isFalse();
                break;
            }
            previous = part.at("/continuation/cursor").asText();
            assertThat(part.at("/pageInfo/cursor").asText()).isEqualTo(previous);
            assertThat(part.at("/continuation/offset").asInt()).isEqualTo(offset);
            args.put("cursor", previous);
        } while (offset < expected.size());
        assertThat(pages).isGreaterThan(1);
        assertThat(executions.get()).isEqualTo(pages);
        args.put("cursor", " ".repeat(128) + previous);
        var invalid = tool.handle(args);
        assertThat(invalid.diagnostics()).extracting(d -> d.code()).contains("impact.invalid_cursor");
        assertThat(invalid.impacted().getFirst().artifactId()).isEqualTo(fixture.expectedIds().getFirst());
        args.put("cursor", previous);
        args.put("maxDepth", 3);
        var changed = tool.handle(args);
        assertThat(changed.diagnostics()).extracting(d -> d.code()).contains("impact.cursor_origin_mismatch");
        assertThat(changed.impacted()).extracting(h -> h.artifactId()).contains(fixture.deepId());
        assertThat(changed.impacted().getFirst().artifactId()).isEqualTo(fixture.expectedIds().getFirst());
    }

    @Test
    void cacheKeepsCanonicalBytesWhenReadsUseDifferentBounds() throws Exception {
        Fixture fixture = indexed(401, 400);
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(fixture.service()));
        AtomicInteger executions = new AtomicInteger();
        MaddSeamTestSupport served = served(tool, executions);
        Map<String, Object> args = arguments(400, "auto");
        String canonical = ResponseJson.toJson(ImpactTool.toPayload(tool.handle(args), null));
        assertThat(canonical.getBytes(StandardCharsets.UTF_8).length).isBetween(DIRECT_BOUND + 1, READER_BOUND);
        String handle = served.call("impact", args).path("resultHandle").asText();
        Map<String, Object> defaultRead = Map.of("resultHandle", handle);
        String first = served.callText("read_cached_result", defaultRead);
        String full = served.callText("read_cached_result", Map.of("resultHandle", handle, "maxResponseSize", READER_BOUND));
        String smaller = served.callText("read_cached_result", Map.of("resultHandle", handle, "maxResponseSize", 8_192));
        assertThat(full).isEqualTo(canonical);
        assertThat(ids(JSON.readTree(first))).isNotEmpty();
        assertThat(ids(JSON.readTree(smaller)).size()).isPositive().isLessThan(ids(JSON.readTree(first)).size());
        assertThat(served.callText("read_cached_result", defaultRead)).isEqualTo(first);
        assertThat(served.callText("read_cached_result", Map.of("resultHandle", handle, "maxResponseSize", READER_BOUND)))
                .isEqualTo(canonical);
        assertThat(executions.get()).isEqualTo(1);
    }

    private static Map<String, Object> arguments(int count, String policy) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("artifactId", ORIGIN);
        args.put("maxResults", count);
        args.put("maxDepth", 1);
        args.put("includeMay", true);
        args.put("includeMentions", true);
        args.put("maxResponseSize", 10_000_000);
        args.put("deliveryPolicy", policy);
        return args;
    }

    @Test
    void fixtureRequiresBothWideningControlsAndDepthActuallyLimitsTheChain() throws Exception {
        Fixture fixture = indexed(3, 0);
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(fixture.service()));
        Map<String, Object> args = arguments(10, "direct");
        assertThat(ids(wire(ImpactTool.toPayload(tool.handle(args), null)))).containsExactlyElementsOf(fixture.expectedIds());
        for (String control : List.of("includeMay", "includeMentions")) {
            Map<String, Object> narrowed = new LinkedHashMap<>(args);
            narrowed.put(control, false);
            assertThat(ids(wire(ImpactTool.toPayload(tool.handle(narrowed), null)))).as(control).isEmpty();
        }
        args.put("maxDepth", 2);
        List<String> expected = new ArrayList<>(fixture.expectedIds());
        expected.add(fixture.deepId());
        assertThat(ids(wire(ImpactTool.toPayload(tool.handle(args), null)))).containsExactlyElementsOf(expected);
    }

    private static MaddSeamTestSupport served(ImpactTool tool, AtomicInteger executions) {
        MaddSeamTestSupport served = new MaddSeamTestSupport();
        served.register("impact", DIRECT_BOUND, in -> {
            executions.incrementAndGet();
            return ImpactTool.toPayload(tool.handle(in), null);
        });
        return served;
    }

    private record Fixture(RetrievalService service, List<String> expectedIds, String deepId) {}

    private Fixture indexed(int count, int padding) {
        List<Artifact> artifacts = new ArrayList<>(List.of(artifact(ORIGIN, "run")));
        List<Link> links = new ArrayList<>();
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String id = "java.method:q.C%06d%s#c()".formatted(i, "x".repeat(padding));
            expected.add(id);
            artifacts.add(artifact(id, "c"));
            links.add(link(id, ORIGIN));
        }
        String deepId = "java.method:q.Deep#deep()";
        artifacts.add(artifact(deepId, "deep"));
        links.add(link(deepId, expected.get(0)));
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifests = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifests.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-11-09T00:00:00Z"));
        return new Fixture(new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifests, projectRoot), List.copyOf(expected), deepId);
    }

    private static Artifact artifact(String id, String name) {
        String file = "src/F" + Math.abs(id.hashCode()) + ".java";
        Evidence evidence = new Evidence("impact-pages", file, 1, 9, name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.method", "p", name, id.substring(id.indexOf(':') + 1), "summary " + name,
                "search " + name, file + ":L1-L9", Map.of(), "impact-pages", "generation-1", List.of(evidence));
    }

    private static Link link(String source, String target) {
        Evidence evidence = new Evidence("impact-pages", "src/link.java", 1, 1, "calls", "fixture", Confidence.EXACT);
        return new Link(source + "|calls|" + target, source, target, "calls", Confidence.EXACT,
                "fixture", Map.of("targetResolution", "may", "invocationForm", "method-ref"),
                "impact-pages", "generation-1", List.of(evidence));
    }
}
