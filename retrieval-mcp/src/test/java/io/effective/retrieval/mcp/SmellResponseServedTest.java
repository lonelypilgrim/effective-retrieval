package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.SmellResponseBounderTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.DetectSmellsTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Real persisted graph -> service -> tool -> JSON-RPC content text, with literal ordered identities. */
class SmellResponseServedTest {
    private static final int LIMIT = 65_536;
    private static final int COUNT = 80;
    private static final String PADDING = "界".repeat(220);
    @TempDir Path projectRoot;
    private final List<LuceneArtifactSearch> indexes = new ArrayList<>();

    @AfterEach
    void releaseIndexes() { indexes.forEach(LuceneArtifactSearch::close); }

    @ParameterizedTest
    @CsvSource({"0,80", "7,80", "0,30", "7,30"})
    void terminalAndNonterminalPageChainsFromZeroAndNonzeroKeepEveryFinding(int offset, int max) throws Exception {
        DetectSmellsTool tool = tool(COUNT, PADDING);
        Map<String, Object> args = controls(max);
        args.put("cursor", "offset:" + offset);
        Map<String, Object> producer = tool.handle(args);
        assertThat(bytes(ResponseJson.toJson(producer))).isGreaterThan(LIMIT);
        assertThat(producer.containsKey("nextCursor")).isEqualTo(max == 30);
        Map<String, Object> allArgs = controls(COUNT);
        List<JsonNode> expected = expanded(JSON.valueToTree(ResponseJson.compact(tool.handle(allArgs))))
                .subList(offset, COUNT);
        assertThat(expected).hasSize(COUNT - offset);
        assertThat(expected.get(0).path("smellId").asText()).isEqualTo("artifact.orphan:" + id(offset, PADDING));
        MaddSeamTestSupport seam = over(tool);
        List<JsonNode> observed = new ArrayList<>();
        int next = offset;
        int pages = 0;
        while (true) {
            String text = seam.callText("detect_smells", args);
            JsonNode out = JSON.readTree(text);
            List<JsonNode> rows = expanded(out);
            assertThat(rows).isNotEmpty();
            assertThat(rows.get(0).path("smellId").asText()).isEqualTo("artifact.orphan:" + id(next, PADDING));
            int kept = rows.size();
            assertThat(out.path("findingsCount").asInt()).isEqualTo(kept);
            assertThat(out.path("freshness").asText()).isEqualTo("FRESH");
            assertThat(out.path("generationId").asText()).isEqualTo("generation-1");
            assertThat(out.path("scopeEcho").path("scope").asText()).isEqualTo("whole-project");
            assertThat(out.path("scopeEcho").path("maxFindings").asInt()).isEqualTo(max);
            assertThat(out.path("scopeEcho").path("minConfidence").asText()).isEqualTo("EXACT");
            assertThat(out.path("scopeEcho").path("smellKinds")).isEqualTo(JSON.valueToTree(List.of("artifact.orphan")));
            assertThat(out.path("responseConfidence").path("countsByBand").path("EXACT").asInt()).isEqualTo(kept);
            assertThat(bytes(text)).isLessThanOrEqualTo(LIMIT);
            assertThat(SmellBoundedSchemaTest.matchesWire(out)).as("actual served schema").isTrue();
            if (out.has("truncation")) assertWireSize(text, LIMIT);
            observed.addAll(rows);
            next += kept;
            assertThat(out.path("omittedCount").asInt()).isEqualTo(COUNT - next);
            pages++;
            assertThat(pages).as("strictly advancing chain").isLessThanOrEqualTo(COUNT);
            if (!out.has("nextCursor")) break;
            assertThat(out.path("nextCursor").asText()).isEqualTo("offset:" + next);
            args.put("cursor", out.get("nextCursor").asText());
        }
        assertThat(pages).isGreaterThan(1);
        assertThat(next).isEqualTo(COUNT);
        assertThat(observed).containsExactlyElementsOf(expected);
        assertThat(observed.stream().map(n -> n.path("smellId").asText()).distinct().count()).isEqualTo(COUNT - offset);
    }

    @ParameterizedTest
    @CsvSource(value = {"bad|0", "offset:-7|0", "offset:99999999999|0", " OFFSET:7 |0", " offset: 7 |7"}, delimiter = '|')
    void requestNormalizationMatchesRealProducerOnOversizedTerminalPages(String cursor, int offset) throws Exception {
        DetectSmellsTool tool = tool(COUNT, PADDING);
        Map<String, Object> args = controls(COUNT);
        args.put("cursor", cursor);
        JsonNode out = over(tool).call("detect_smells", args);
        int kept = out.path("findingsCount").asInt();
        assertThat(kept).isBetween(1, COUNT - offset - 1);
        assertThat(out.path("nextCursor").asText()).isEqualTo("offset:" + (offset + kept));
        assertThat(expanded(out).get(0).path("smellId").asText()).isEqualTo("artifact.orphan:" + id(offset, PADDING));
    }

    @Test
    void supplementaryOversizedProducerReportsActualOriginalAndReturnedBytes() throws Exception {
        DetectSmellsTool tool = tool(4, "𐐀".repeat(2500));
        Map<String, Object> args = controls(4);
        Map<String, Object> producer = tool.handle(args);
        String original = ResponseJson.toJson(producer);
        assertThat(bytes(original)).isGreaterThan(LIMIT);
        String text = over(tool).callText("detect_smells", args);
        JsonNode out = JSON.readTree(text);
        assertWireSize(text, LIMIT);
        assertThat(out.path("truncation").path("measuredOriginalSize").asInt(-1)).isEqualTo(bytes(original));
        int kept = out.path("findingsCount").asInt();
        assertThat(kept).isBetween(1, 3);
        assertThat(expanded(out)).containsExactlyElementsOf(expanded(JSON.readTree(original)).subList(0, kept));
        assertThat(out.path("omittedCount").asInt()).isEqualTo(4 - kept);
        assertThat(out.path("nextCursor").asText()).isEqualTo("offset:" + kept);
    }

    @Test
    void supplementaryProducerContentThatFitsIsNotRefused() throws Exception {
        DetectSmellsTool tool = tool(1, "𐐀".repeat(2500));
        Map<String, Object> args = controls(1);
        Map<String, Object> producer = tool.handle(args);
        String expected = ResponseJson.toJson(producer);
        assertThat(bytes(expected)).isLessThanOrEqualTo(LIMIT);
        assertThat(JSON.writeValueAsBytes(ResponseJson.compact(producer)).length).isGreaterThan(LIMIT);
        assertThat(JSON.readTree(expected).path("findingsCount").asInt()).isEqualTo(1);
        assertThat(over(tool).callText("detect_smells", args)).isEqualTo(expected);
    }

    @Test
    void numericCursorUsesTheSameStringConversionAsTheTool() throws Exception {
        DetectSmellsTool tool = tool(COUNT, PADDING);
        Map<String, Object> args = controls(COUNT);
        args.put("cursor", 7);
        JsonNode out = over(tool).call("detect_smells", args);
        assertThat(out.path("nextCursor").asText()).isEqualTo("offset:" + out.path("findingsCount").asInt());
        assertThat(expanded(out).get(0).path("smellId").asText()).isEqualTo("artifact.orphan:" + id(0, PADDING));
    }

    @ParameterizedTest
    @ValueSource(strings = {"auto", "defer", "direct"})
    void deliveryPolicyDoesNotIntroduceCacheDeferral(String policy) throws Exception {
        DetectSmellsTool tool = tool(COUNT, PADDING);
        Map<String, Object> args = controls(COUNT);
        args.put("deliveryPolicy", policy);
        JsonNode out = over(tool).call("detect_smells", args);
        assertThat(out.path("status").asText()).isEqualTo("ok");
        assertThat(out.path("findingsCount").asInt()).isBetween(1, COUNT - 1);
        assertThat(out.has("resultHandle")).isFalse();
        assertThat(out.path("nextCursor").asText()).isEqualTo("offset:" + out.path("findingsCount").asInt());
    }

    @Test
    void fittingPopulatedAndBeyondEndResponsesKeepExactBytes() throws Exception {
        DetectSmellsTool tool = tool(3, "");
        MaddSeamTestSupport seam = over(tool);
        Map<String, Object> args = controls(50);
        assertThat(seam.callText("detect_smells", args)).isEqualTo(ResponseJson.toJson(tool.handle(args)));
        args.put("cursor", "offset:999");
        String empty = seam.callText("detect_smells", args);
        assertThat(empty).isEqualTo(ResponseJson.toJson(tool.handle(args)));
        assertThat(JSON.readTree(empty).path("findingsCount").asInt()).isZero();
        assertThat(JSON.readTree(empty).has("truncation")).isFalse();
    }

    @Test
    void notIndexedResponseKeepsExactBytes() throws Exception {
        DetectSmellsTool tool = new DetectSmellsTool(new McpRetrievalFacade(new RetrievalService()));
        assertThat(over(tool).callText("detect_smells", Map.of())).isEqualTo(ResponseJson.toJson(tool.handle(Map.of())));
    }

    @Test
    void giantScopeFromRealProducerYieldsEnvelopeRefusal() throws Exception {
        DetectSmellsTool tool = tool(3, "");
        Map<String, Object> args = controls(50);
        args.put("scope", "artifactId:" + "x".repeat(70_000));
        assertThat(bytes(ResponseJson.toJson(tool.handle(args)))).isGreaterThan(LIMIT);
        String text = over(tool).callText("detect_smells", args);
        JsonNode out = JSON.readTree(text);
        assertRefusal(out, "envelope_too_large");
        assertWireSize(text, LIMIT);
        assertThat(SmellBoundedSchemaTest.matchesWire(out)).isTrue();
    }

    private static Map<String, Object> controls(int max) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("scope", "whole-project");
        args.put("smellKinds", List.of("artifact.orphan"));
        args.put("minConfidence", "EXACT");
        args.put("maxFindings", max);
        return args;
    }

    private static MaddSeamTestSupport over(DetectSmellsTool tool) {
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.gateway.register(tool.descriptor(), tool::handle);
        return seam;
    }

    private DetectSmellsTool tool(int count, String padding) {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String path = "src/N" + i + ".java";
            String id = id(i, padding);
            Evidence evidence = new Evidence("smell-fixture", path, 2, 8, "node", "fixture", Confidence.EXACT);
            artifacts.add(new Artifact(id, "java.class", "p", "N" + i, id, "node", "node", path + ":2",
                    Map.of(), "smell-fixture", "generation-1", List.of(evidence)));
        }
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        indexes.add(lucene);
        lucene.index(artifacts, "generation-1");
        GraphSnapshotStore store = new GraphSnapshotStore();
        store.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                store.build("generation-1", "generation-1", artifacts, List.of()));
        IndexingManifestStore manifests = new IndexingManifestStore();
        manifests.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                count, Map.of(), List.of(), List.of(), "2026-11-09T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), store, manifests, projectRoot);
        return new DetectSmellsTool(new McpRetrievalFacade(service));
    }

    private static String id(int index, String padding) { return "java.class:N%03d".formatted(index) + padding; }
}
