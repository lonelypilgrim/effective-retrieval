package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.FactResponseBounderTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.CheckFactsTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Constructed graph facts persisted through Lucene/store -> real claim evaluator -> MCP content. */
class FactResponseServedTest {
    private static final int LIMIT = 65_536;
    private static final int PADDING = 600;
    private static final String GIANT = "java.class:" + "G".repeat(31_989);
    @TempDir Path root;
    private final List<LuceneArtifactSearch> indexes = new ArrayList<>();

    @AfterEach
    void closeOwnedIndexes() { indexes.forEach(LuceneArtifactSearch::close); }

    @Test
    void supplementaryOversizedProducerReportsActualOriginalAndReturnedBytes() throws Exception {
        List<Artifact> artifacts = new ArrayList<>();
        List<Map<String, Object>> claims = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            artifacts.add(artifact("java.class:N" + i + "𐐀".repeat(5000), "pkg.Long" + i, "src/Long" + i + ".java", "generation-1"));
            claims.add(claim("pkg.Long" + i, "java.class"));
        }
        CheckFactsTool tool = persisted(artifacts, "generation-1");
        Map<String, Object> args = Map.of("claims", claims);
        Map<String, Object> producer = tool.handle(args);
        String original = ResponseJson.toJson(producer);
        assertThat(bytes(original)).isGreaterThan(LIMIT);
        String text = over(tool, new AtomicInteger()).callText("check_facts", args);
        JsonNode out = JSON.readTree(text);
        assertSize(text, LIMIT);
        assertThat(out.path("truncation").path("measuredOriginalSize").asInt(-1)).isEqualTo(bytes(original));
        assertThat(out.path("results").size()).isEqualTo(1);
        assertThat(expanded(out, "results")).containsExactlyElementsOf(expanded(JSON.readTree(original), "results").subList(0, 1));
        assertThat(out.path("rollup").path("confirmed").asInt()).isEqualTo(2);
        assertThat(out.path("truncation").path("nextClaimIndex").asInt()).isEqualTo(1);
    }

    @Test
    void supplementaryProducerContentThatFitsIsNotRefused() throws Exception {
        String largeId = "java.class:" + "𐐀".repeat(5000);
        CheckFactsTool tool = persisted(List.of(artifact(largeId, "pkg.Long", "src/Long.java", "generation-1")), "generation-1");
        Map<String, Object> args = Map.of("claims", List.of(claim("pkg.Long", "java.class")));
        Map<String, Object> producer = tool.handle(args);
        String expected = ResponseJson.toJson(producer);
        assertThat(bytes(expected)).isLessThanOrEqualTo(LIMIT);
        assertThat(JSON.writeValueAsBytes(ResponseJson.compact(producer)).length).isGreaterThan(LIMIT);
        assertThat(JSON.readTree(expected).path("rollup").path("confirmed").asInt()).isEqualTo(1);
        assertThat(over(tool, new AtomicInteger()).callText("check_facts", args)).isEqualTo(expected);
    }

    @Test
    void realOversizedBatchRecoversEveryClaimOnceAndKeepsHiddenRefutations() throws Exception {
        CheckFactsTool tool = normalTool(60, PADDING, "generation-1");
        List<Map<String, Object>> claims = claims(60, PADDING);
        Map<String, Object> original = tool.handle(Map.of("claims", claims));
        assertThat(bytes(ResponseJson.toJson(original))).isGreaterThan(LIMIT);
        assertThat(rows(original)).hasSize(50);
        assertThat(original.get("omittedCount")).isEqualTo(10);
        assertThat(json(original.get("rollup")).path("refuted").asInt()).isEqualTo(1);
        assertThat(original.get("generationId")).isEqualTo("generation-1");
        List<JsonNode> expected = new ArrayList<>();
        for (Map<String, Object> row : rows(original)) expected.add(JSON.readTree(ResponseJson.toJson(row)));
        for (Map<String, Object> row : rows(tool.handle(Map.of("claims", claims.subList(50, 60)))))
            expected.add(JSON.readTree(ResponseJson.toJson(row)));
        AtomicInteger calls = new AtomicInteger();
        MaddSeamTestSupport seam = over(tool, calls);
        List<JsonNode> delivered = new ArrayList<>();
        int start = 0, pages = 0, overlappingRefutations = 0;
        while (start < claims.size()) {
            Map<String, Object> args = Map.of("claims", claims.subList(start, claims.size()));
            Map<String, Object> producer = tool.handle(args);
            String text = seam.callText("check_facts", args);
            JsonNode out = JSON.readTree(text);
            int kept = out.path("results").size();
            assertThat(kept).as("progress at input position %s", start).isBetween(1, claims.size() - start);
            assertPrefix(out, producer);
            assertThat(out.path("rollup")).isEqualTo(json(producer.get("rollup")));
            assertThat(out.path("generationId").asText()).isEqualTo("generation-1").isNotEmpty();
            assertThat(out.path("omittedCount").asInt()).isEqualTo(Math.max(0, claims.size() - start - 50));
            assertThat(FactResponseSchemaTest.matches(out)).isTrue();
            assertThat(bytes(text)).isLessThanOrEqualTo(LIMIT);
            if (out.path("truncated").asBoolean()) {
                assertThat(out.path("truncation").path("nextClaimIndex").asInt()).isEqualTo(kept);
                assertThat(out.path("truncation").path("evaluatedClaims").asInt()).isEqualTo(rows(producer).size());
                assertThat(out.path("truncation").path("droppedResults").asInt()).isEqualTo(rows(producer).size() - kept);
                assertSize(text, LIMIT);
                assertMaximal(out, producer, LIMIT);
            }
            List<JsonNode> expanded = expanded(out, "results");
            if (start == 0) {
                assertThat(kept).isLessThan(49);
                assertThat(expanded).allSatisfy(row -> assertThat(row.path("verdict").asText()).isEqualTo("confirmed"));
                assertThat(out.path("rollup").path("refuted").asInt()).isEqualTo(1);
                assertThat(expanded.getFirst().path("subject").path("resolvedId").asText()).isEqualTo(id(0, PADDING));
                assertThat(expanded.getFirst().path("evidence").get(0).path("sourcePath").asText()).isEqualTo("src/C0.java");
                assertThat(expanded.getFirst().path("evidence").get(0).path("lineStart").asInt()).isEqualTo(2);
                assertThat(expanded.getFirst().path("evidence").get(0).path("lineEnd").asInt()).isEqualTo(8);
                assertThat(seam.callText("check_facts", args)).isEqualTo(text);
                pages++;
            }
            overlappingRefutations += out.path("rollup").path("refuted").asInt();
            delivered.addAll(expanded);
            start += kept;
            pages++;
            assertThat(calls.get()).isEqualTo(pages);
            assertThat(out.has("resultHandle")).isFalse();
            assertThat(out.has("nextCursor")).isFalse();
        }
        assertThat(delivered).containsExactlyElementsOf(expected).hasSize(60);
        assertThat(delivered.get(15)).isEqualTo(delivered.get(16));
        assertThat(delivered.stream().filter(row -> row.path("verdict").asText().equals("refuted")).count()).isEqualTo(1);
        assertThat(overlappingRefutations).isGreaterThan(1);
        assertThat(delivered.get(49).path("verdict").asText()).isEqualTo("refuted");
    }

    @Test
    void realFirstRowRefusalUsesValidShortInputsAndRetainsKnownRefutations() throws Exception {
        CheckFactsTool tool = giantTool();
        List<Map<String, Object>> claims = List.of(claim("pkg.Giant", "java.class"), claim("pkg.C0", "java.method"));
        for (Map<String, Object> claim : claims) {
            assertThat(json(claim).path("subject").path("ref").asText().length()).isLessThanOrEqualTo(4096);
            assertThat(json(claim).path("kind").asText().length()).isLessThanOrEqualTo(128);
        }
        Map<String, Object> producer = tool.handle(Map.of("claims", claims));
        JsonNode first = json(rows(producer).getFirst());
        assertThat(first.path("verdict").asText()).isEqualTo("confirmed");
        assertThat(first.path("subject").path("resolution").asText()).isEqualTo("EXACT");
        assertThat(first.path("subject").path("resolvedId").asText()).isEqualTo(GIANT);
        assertThat(first.path("reason").asText()).isEqualTo(GIANT + " has kind java.class");
        int rowBytes = bytes(ResponseJson.toJson(rows(producer).getFirst()));
        System.out.println("ER423 real indivisible producer row UTF8 bytes=" + rowBytes);
        assertThat(bytes(GIANT)).isEqualTo(32_000).isLessThan(32_766);
        assertThat(rowBytes).isGreaterThan(LIMIT);
        String text = over(tool, new AtomicInteger()).callText("check_facts", Map.of("claims", claims));
        JsonNode out = JSON.readTree(text);
        assertRefusal(out, "first_row_too_large");
        assertThat(out.path("evaluatedRollup")).isEqualTo(json(producer.get("rollup")));
        assertThat(out.path("evaluatedRollup").path("refuted").asInt()).isEqualTo(1);
        assertThat(FactResponseSchemaTest.matches(out)).isTrue();
        assertSize(text, LIMIT);
    }

    @Test
    void laterSuffixStopsAtItsIndivisibleFirstClaimWithoutSkipping() throws Exception {
        CheckFactsTool tool = giantTool();
        List<Map<String, Object>> claims = new ArrayList<>();
        for (int i = 0; i < 7; i++) claims.add(claim("pkg.C" + i, "java.class"));
        claims.add(claim("pkg.Giant", "java.class"));
        claims.add(claim("pkg.C0", "java.method"));
        MaddSeamTestSupport seam = over(tool, new AtomicInteger());
        JsonNode first = seam.call("check_facts", Map.of("claims", claims));
        assertThat(first.path("results").size()).isEqualTo(7);
        assertThat(first.path("truncation").path("nextClaimIndex").asInt()).isEqualTo(7);
        JsonNode next = seam.call("check_facts", Map.of("claims", claims.subList(7, claims.size())));
        assertRefusal(next, "first_row_too_large");
        assertThat(next.path("evaluatedRollup").path("confirmed").asInt()).isEqualTo(1);
        assertThat(next.path("evaluatedRollup").path("refuted").asInt()).isEqualTo(1);
        assertThat(next.path("diagnostics").toString()).contains("suffix", "--claims");
    }

    @ParameterizedTest
    @ValueSource(strings = {"predicate", "maxHops"})
    void realOversizedValidationErrorsKeepCodeWithoutEchoingRejectedValues(String field) throws Exception {
        CheckFactsTool tool = normalTool(1, 0, "generation-1");
        Map<String, Object> claim = new LinkedHashMap<>(claim("pkg.C0", "java.class"));
        String rejected = "REJECTED_VALUE_" + "x".repeat(70_000);
        claim.put(field, rejected);
        Map<String, Object> args = Map.of("claims", List.of(claim));
        assertThat(bytes(ResponseJson.toJson(tool.handle(args)))).isGreaterThan(LIMIT);
        String text = over(tool, new AtomicInteger()).callText("check_facts", args);
        JsonNode out = JSON.readTree(text);
        assertThat(out.path("status").asText()).isEqualTo("error");
        assertThat(out.path("truncated").asBoolean()).isTrue();
        JsonNode diagnostic = out.path("diagnostics").get(0);
        assertThat(diagnostic.path("code").asText()).isEqualTo("check_facts.malformed_claim");
        assertThat(diagnostic.path("severity").asText()).isEqualTo("error");
        assertThat(diagnostic.path("message").asText()).contains("parameters");
        for (ClaimPredicate predicate : ClaimPredicate.values()) assertThat(diagnostic.path("message").asText()).contains(predicate.token());
        assertThat(text).doesNotContain("REJECTED_VALUE_", "xxxxxxxxxx");
        for (String key : List.of("results", "rollup", "evaluatedRollup", "omittedCount")) assertThat(out.has(key)).isFalse();
        assertThat(out.path("truncation").has("droppedResults")).isFalse();
        assertThat(FactResponseSchemaTest.matches(out)).isTrue();
        assertSize(text, LIMIT);
    }

    @Test
    void fittingPopulatedEmptyMalformedAndNotIndexedKeepTheirExactBytesAndSchemas() throws Exception {
        CheckFactsTool tool = normalTool(3, 0, "generation-1");
        List<Map<String, Object>> requests = List.of(Map.of("claims", List.of(claim("pkg.C0", "java.class"))),
                Map.of("claims", List.of()), Map.of("claims", List.of(Map.of("predicate", "wrong"))));
        MaddSeamTestSupport seam = over(tool, new AtomicInteger());
        for (Map<String, Object> request : requests) {
            String original = ResponseJson.toJson(tool.handle(request));
            String text = seam.callText("check_facts", request);
            assertThat(text).isEqualTo(original);
            assertThat(FactResponseSchemaTest.matches(JSON.readTree(text))).isTrue();
        }
        JsonNode empty = seam.call("check_facts", Map.of("claims", List.of()));
        assertThat(empty.has("results")).isFalse();
        assertThat(empty.has("diagnostics")).isFalse();
        assertThat(empty.path("generationId").asText()).isEqualTo("generation-1");
        assertThat(empty.path("rollup").size()).isEqualTo(6);
        empty.path("rollup").forEach(count -> assertThat(count.asInt(-1)).isZero());
        assertThat(FactResponseSchemaTest.branches(empty)).containsExactly(0);
        CheckFactsTool unindexed = new CheckFactsTool(new McpRetrievalFacade(new RetrievalService()));
        Map<String, Object> args = Map.of("claims", List.of(claim("absent", "java.class")));
        String text = over(unindexed, new AtomicInteger()).callText("check_facts", args);
        assertThat(text).isEqualTo(ResponseJson.toJson(unindexed.handle(args)));
        assertThat(JSON.readTree(text).path("diagnostics").get(0).path("code").asText()).isEqualTo("check_facts.not_indexed");
        assertThat(FactResponseSchemaTest.matches(JSON.readTree(text))).isTrue();
    }

    @Test
    void loadedEmptyIndexStillEvaluatesWithItsOriginalWarning() throws Exception {
        CheckFactsTool tool = normalTool(0, 0, "generation-empty");
        Map<String, Object> args = Map.of("claims", List.of(claim("absent", "java.class")));
        String text = over(tool, new AtomicInteger()).callText("check_facts", args);
        assertThat(text).isEqualTo(ResponseJson.toJson(tool.handle(args)));
        JsonNode out = JSON.readTree(text);
        assertThat(out.path("results").get(0).path("verdict").asText()).isEqualTo("subject-not-found");
        assertThat(out.path("diagnostics").get(0).path("code").asText()).isEqualTo("check_facts.empty_index");
        assertThat(FactResponseSchemaTest.matches(out)).isTrue();
        assertThat(FactResponseSchemaTest.branches(out)).containsExactly(0);
    }

    @Test
    void generationChangeOnRetryIsVisibleAndRequiresRestart() throws Exception {
        List<Map<String, Object>> claims = claims(60, PADDING);
        CheckFactsTool firstTool = normalTool(60, PADDING, "generation-1");
        JsonNode first = over(firstTool, new AtomicInteger()).call("check_facts", Map.of("claims", claims));
        int next = first.path("truncation").path("nextClaimIndex").asInt();
        assertThat(next).isBetween(1, 49);
        CheckFactsTool replacement = normalTool(60, PADDING, "generation-2");
        JsonNode second = over(replacement, new AtomicInteger()).call("check_facts", Map.of("claims", claims.subList(next, 60)));
        assertThat(first.path("generationId").asText()).isEqualTo("generation-1");
        assertThat(second.path("generationId").asText()).isEqualTo("generation-2");
        assertThat(second.path("generationId")).isNotEqualTo(first.path("generationId"));
        assertThat(second.path("diagnostics").toString()).contains("restart", "generation");
    }

    @ParameterizedTest
    @ValueSource(strings = {"json", "sexpr"})
    void existingResponseFormatStillServesJson(String format) throws Exception {
        CheckFactsTool tool = normalTool(20, PADDING, "generation-1");
        JsonNode out = over(tool, new AtomicInteger()).call("check_facts", Map.of("claims", claims(20, PADDING), "responseFormat", format));
        assertThat(out.path("results").size()).isBetween(1, 19);
        assertThat(out.path("truncated").asBoolean()).isTrue();
    }

    // ===== feature 496 (T022): witness paths and candidates through bounded delivery =====

    /** 25 disjoint 10-hop chains; claim c reaches chain c end to end, claim 25+c misses near chain c's names. */
    private static final int CHAINS = 25;

    private static String node(int chain, int n) {
        return "java.class:K%02d_%02d_".formatted(chain, n) + "界".repeat(40);
    }

    private CheckFactsTool chainTool(String generation) {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        for (int c = 0; c < CHAINS; c++) {
            for (int n = 0; n <= 10; n++) {
                artifacts.add(artifact(node(c, n), "pkg.N%02dx%02d".formatted(c, n), "src/N" + c + "_" + n + ".java",
                        generation));
                if (n > 0) {
                    Evidence ev = new Evidence("fact-fixture", "src/N" + c + "_" + (n - 1) + ".java", n, n, "call",
                            "fixture", Confidence.EXACT);
                    links.add(new Link("l" + c + "_" + n, node(c, n - 1), node(c, n), "calls", Confidence.EXACT,
                            "calls", Map.of(), "fact-fixture", generation, List.of(ev)));
                }
            }
        }
        return persisted(artifacts, links, generation);
    }

    private static List<Map<String, Object>> chainClaims() {
        List<Map<String, Object>> claims = new ArrayList<>();
        for (int c = 0; c < CHAINS; c++) {
            claims.add(Map.of("predicate", "reaches", "subject", Map.of("ref", node(c, 0)), "object",
                    Map.of("ref", node(c, 10)), "maxHops", 10));
        }
        for (int c = 0; c < CHAINS; c++) {
            // "N07x0" is one deletion from N07x00..N07x09 and matches no name: three candidates, never resolved.
            claims.add(Map.of("predicate", "exists", "subject", Map.of("ref", "N%02dx0".formatted(c))));
        }
        return claims;
    }

    @Test
    void pathsAndCandidatesSurviveBoundedDeliveryCompleteAndInOrder() throws Exception {
        CheckFactsTool tool = chainTool("generation-1");
        List<Map<String, Object>> claims = chainClaims();
        Map<String, Object> original = tool.handle(Map.of("claims", claims));
        assertThat(bytes(ResponseJson.toJson(original))).isGreaterThan(LIMIT);
        List<Map<String, Object>> producerRows = rows(original);
        assertThat(producerRows).hasSize(50);
        for (int c = 0; c < CHAINS; c++) {
            Map<String, Object> reach = producerRows.get(c);
            assertThat(reach).containsEntry("verdict", "confirmed");
            assertThat((List<?>) reach.get("witnessPath")).hasSize(10);
            Map<String, Object> miss = producerRows.get(CHAINS + c);
            assertThat(miss).containsEntry("verdict", "subject-not-found");
            assertThat(json(miss.get("candidates")).findValuesAsText("id"))
                    .containsExactly(node(c, 0), node(c, 1), node(c, 2));
        }
        List<JsonNode> expected = new ArrayList<>();
        for (Map<String, Object> row : producerRows) expected.add(JSON.readTree(ResponseJson.toJson(row)));

        MaddSeamTestSupport seam = over(tool, new AtomicInteger());
        List<JsonNode> delivered = new ArrayList<>();
        int start = 0, truncatedPages = 0;
        while (start < claims.size()) {
            Map<String, Object> args = Map.of("claims", claims.subList(start, claims.size()));
            Map<String, Object> producer = tool.handle(args);
            String text = seam.callText("check_facts", args);
            JsonNode out = JSON.readTree(text);
            int kept = out.path("results").size();
            assertThat(kept).as("progress at input position %s", start).isBetween(1, claims.size() - start);
            assertPrefix(out, producer);
            assertThat(FactResponseSchemaTest.matches(out)).isTrue();
            assertThat(bytes(text)).isLessThanOrEqualTo(LIMIT);
            if (out.path("truncated").asBoolean()) {
                truncatedPages++;
                assertThat(out.path("truncation").path("droppedResults").asInt())
                        .isEqualTo(rows(producer).size() - kept);
                assertThat(out.path("truncation").path("nextClaimIndex").asInt()).isEqualTo(kept);
                assertMaximal(out, producer, LIMIT);
            }
            List<JsonNode> page = expanded(out, "results");
            for (int i = 0; i < page.size(); i++) {
                assertThat(page.get(i)).as("delivered row %s is the producer's complete row", start + i)
                        .isEqualTo(JSON.readTree(ResponseJson.toJson(rows(producer).get(i))));
            }
            delivered.addAll(page);
            start += kept;
        }
        assertThat(truncatedPages).as("the batch must really exercise partial delivery").isPositive();
        assertThat(delivered).containsExactlyElementsOf(expected);
    }

    @Test
    void identicalPathRowsHoistIntoResultsDefaultsAndRestoreExactly() throws Exception {
        CheckFactsTool tool = chainTool("generation-1");
        Map<String, Object> reach = chainClaims().getFirst();
        // Rule 3 hoists only arrays of 8+ maps: ten identical rows hoist the whole path into resultsDefaults, and
        // each path's shared hop keys into witnessPathDefaults first (bottom-up).
        Map<String, Object> args = Map.of("claims", java.util.Collections.nCopies(10, reach));
        Map<String, Object> producer = tool.handle(args);
        JsonNode out = JSON.readTree(over(tool, new AtomicInteger()).callText("check_facts", args));
        assertThat(out.path("resultsDefaults").path("witnessPath").size()).isEqualTo(10);
        assertThat(out.path("resultsDefaults").path("witnessPathDefaults").path("type").asText()).isEqualTo("calls");
        assertThat(FactResponseSchemaTest.matches(out)).isTrue();
        List<JsonNode> restored = expanded(out, "results");
        assertThat(restored).hasSize(10);
        for (int i = 0; i < 10; i++) {
            assertThat(restored.get(i)).isEqualTo(JSON.readTree(ResponseJson.toJson(rows(producer).get(i))));
        }
    }

    private static MaddSeamTestSupport over(CheckFactsTool tool, AtomicInteger calls) {
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.gateway.register(tool.descriptor(), args -> { calls.incrementAndGet(); return tool.handle(args); });
        return seam;
    }

    private CheckFactsTool normalTool(int count, int padding, String generation) {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < count; i++) artifacts.add(artifact(id(i, padding), "pkg.C" + i, "src/C" + i + ".java", generation));
        return persisted(artifacts, generation);
    }

    private CheckFactsTool giantTool() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact(GIANT, "pkg.Giant", "src/" + "nested/".repeat(426) + "Giant.java", "generation-1"));
        for (int i = 0; i < 7; i++) artifacts.add(artifact(id(i, 0), "pkg.C" + i, "src/C" + i + ".java", "generation-1"));
        return persisted(artifacts, "generation-1");
    }

    private CheckFactsTool persisted(List<Artifact> artifacts, String generation) {
        return persisted(artifacts, List.of(), generation);
    }

    private CheckFactsTool persisted(List<Artifact> artifacts, List<Link> links, String generation) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        indexes.add(lucene);
        lucene.index(artifacts, generation);
        GraphSnapshotStore store = new GraphSnapshotStore();
        store.save(IndexingCoordinator.graphSnapshotPath(root), store.build(generation, generation, artifacts, links));
        IndexingManifestStore manifests = new IndexingManifestStore();
        manifests.save(IndexingCoordinator.manifestPath(root), new IndexingManifest(generation,
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-11-10T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), store, manifests, root)
                .withEdgeTypeRegistry(EdgeTypeRegistry.build(List.of(), null)).withDeclaredArtifactKinds(Set.of("java.class"));
        return new CheckFactsTool(new McpRetrievalFacade(service));
    }

    private static Artifact artifact(String id, String name, String path, String generation) {
        Evidence evidence = new Evidence("fact-fixture", path, 2, 8, "class", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "root", name.substring(name.lastIndexOf('.') + 1), name,
                "class", "class", path + ":2", Map.of(), "fact-fixture", generation, List.of(evidence));
    }

    private static List<Map<String, Object>> claims(int count, int padding) {
        List<Map<String, Object>> claims = new ArrayList<>();
        for (int i = 0; i < count; i++) claims.add(claim(id(i == 16 ? 15 : i, padding), i == 49 ? "java.method" : "java.class"));
        return claims;
    }

    private static Map<String, Object> claim(String ref, String kind) {
        return Map.of("predicate", "has-kind", "subject", Map.of("ref", ref), "kind", kind);
    }

    private static String id(int i, int padding) { return "java.class:C%03d_".formatted(i) + "界".repeat(padding); }
}
