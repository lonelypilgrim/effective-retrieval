package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.plugin.InvocationProvider.Token;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.FileFactCache.FileFactEntry;
import io.effective.retrieval.graph.snapshot.CachingGraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class IncomingEvidenceTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String GEN = "publication-2";
    private static final String PRIOR = "publication-1";
    private static final String PRODUCER = "java-source";
    private static final Artifact TARGET = method("Ledger", "post", false);
    private static final Artifact CALLER = method("LedgerTest", "roundTrip", true);
    private static final Artifact OTHER = method("Audit", "record", false);
    private static final List<Artifact> METHODS = List.of(TARGET, CALLER, OTHER);
    private static final String FILE = CALLER.sourceLocation();
    private static final Map<String, Object> PROOF = Map.of(
            "sourcePath", FILE, "callKind", "method", "invocationForm", "direct",
            "targetResolution", "must", "candidateIds", List.of(TARGET.id()), "candidateCount", 1,
            "targetPrecision", "resolved", "resolutionStrategy", "exact");

    @TempDir Path root;
    private Path graph;
    private Path cache;
    private final IncomingEvidence reader = new IncomingEvidence();
    private final GraphSnapshotStore store = new CachingGraphSnapshotStore();

    @BeforeEach
    void publish() throws IOException {
        root = root.toRealPath();
        Path workspace = Files.createDirectory(root.resolve(".effective-retrieval"));
        graph = workspace.resolve("graph-snapshot.json");
        cache = FileFactCache.cachePath(workspace);
        publishCalls(GEN);
    }

    private static Evidence range(String path, int start, int end) {
        return new Evidence(PRODUCER, path, start, end, "private snippet " + start,
                "private reason", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
    }

    private static Artifact method(String owner, String name, boolean test) {
        String path = (test ? "src/test/" : "src/main/") + owner + ".java";
        String qualified = "demo." + owner + "#" + name + "()";
        return new Artifact("java.method:" + qualified, "java.method", "accounts", name,
                qualified, "private summary", "private body", path,
                Map.of("testScope", test, "notes", "private notes"), PRODUCER, "artifacts-1",
                List.of(range(path, 7, 26)));
    }

    private static Link site(String generation, int start, int end) {
        var fields = new LinkedHashMap<>(PROOF);
        fields.put("notes", "private notes");
        return new Link("proof-" + start, CALLER.id(), TARGET.id(), "calls", Confidence.INFERRED,
                "private reason", fields, PRODUCER, generation, List.of(range(FILE, start, end)));
    }

    private static Link otherEdge(Artifact from, Artifact to, String type) {
        return new Link("edge-" + type, from.id(), to.id(), type, Confidence.HEURISTIC,
                "private reason", Map.of(), "other-plugin", GEN,
                List.of(range(from.sourceLocation(), 8, 8)));
    }

    private static String hash(Artifact artifact) {
        return FileFactCache.contentHash(artifact.searchableText().concat(artifact.name()).getBytes(UTF_8));
    }

    private static FileFactEntry entry(Artifact artifact, List<Link> links) {
        return new FileFactEntry(hash(artifact), List.of(artifact), links, List.of(PRODUCER),
                List.of(artifact.id()));
    }

    private void publishCalls(String extraction) {
        // Deliberately non-lexical order. The first raw proof owns the merged edge ID.
        Link first = site(extraction, 20, 21);
        Link second = site(extraction, 11, 11);
        Link outgoing = otherEdge(TARGET, OTHER, "calls");
        Link unrelated = otherEdge(OTHER, TARGET, "reads");
        store.save(graph, store.build(GEN, GEN, METHODS, List.of(first, outgoing, unrelated, second)));
        saveFacts(GEN, Map.of(FILE, entry(CALLER, List.of(first, second)),
                TARGET.sourceLocation(), entry(TARGET, List.of(outgoing)),
                OTHER.sourceLocation(), entry(OTHER, List.of(unrelated))));
    }

    private void saveFacts(String generation, Map<String, FileFactEntry> entries) {
        var header = new FileFactCache.CacheHeader(FileFactCache.CACHE_SCHEMA_VERSION,
                LuceneArtifactSearch.INDEX_SCHEMA_VERSION, List.of(PRODUCER), "profile", generation);
        FileFactCache.save(cache.getParent(), FileFactCache.of(header, entries, Map.of(), List.of("calls")));
    }

    private Evidence reference(String snippet, int line) {
        return new Evidence(PRODUCER, FILE, line, line, snippet, "private reason",
                Confidence.INFERRED, EvidencePrecision.EXACT_RANGE);
    }

    private void repeated(String generation, List<Evidence> evidence) {
        var edge = new Link("pair", CALLER.id(), TARGET.id(), "calls", Confidence.INFERRED,
                "private reason", PROOF, PRODUCER, generation, evidence);
        store.save(graph, store.build(GEN, GEN, METHODS, List.of(edge)));
        saveFacts(GEN, Map.of(FILE, entry(CALLER, List.of(edge)),
                TARGET.sourceLocation(), entry(TARGET, List.of()),
                OTHER.sourceLocation(), entry(OTHER, List.of())));
    }

    @Test
    void contentHashesMatchOriginalReferencesWithoutExposingText() throws IOException {
        repeated(GEN, List.of(reference("right.post()", 12), reference("left.post()", 12),
                reference("other.post()", 18), range(FILE, 12, 13)));
        byte[] bytes = incoming(false);
        var result = JSON.readTree(bytes);
        assertEquals("pair", result.at("/links/0/id").asText());
        var evidence = result.at("/links/0/evidence");
        assertEquals(4, evidence.size());
        assertEquals(FileFactCache.contentHash("right.post()".getBytes(UTF_8)),
                evidence.get(0).required("contentHash").textValue());
        assertEquals(FileFactCache.contentHash("left.post()".getBytes(UTF_8)),
                evidence.get(1).required("contentHash").textValue());
        assertEquals(12, evidence.get(0).required("lineStart").asInt());
        assertEquals(12, evidence.get(1).required("lineEnd").asInt());
        assertThat(evidence.get(2).has("contentHash")).isFalse();
        assertThat(evidence.get(3).has("contentHash")).isFalse();
        assertThat(result.required("artifacts").findValues("contentHash")).isEmpty();
        assertThat(new String(bytes, UTF_8)).doesNotContain("private", "snippet", "right.", "left.", "other.");
        var again = JSON.readTree(incoming(false));
        assertEquals(result, again);
        var declarations = JSON.readTree(reader.read(root, store, GEN, List.of(CALLER.id()), null, false));
        assertThat(declarations.findValues("contentHash")).isEmpty();
        assertThat(declarations.required("links").isEmpty()).isTrue();
    }

    @Test
    void utf8DigestBoundaryDoesNotDropLongOrNullReferences() throws IOException {
        String limit = "Δ".repeat(128);
        assertEquals(256, limit.getBytes(UTF_8).length);
        repeated(GEN, List.of(reference(limit, 10), reference(limit + "a", 10),
                reference(null, 10), reference("x", 11), reference("y", 11)));
        var evidence = JSON.readTree(incoming(false)).at("/links/0/evidence");
        assertEquals(5, evidence.size());
        assertEquals(FileFactCache.contentHash(limit.getBytes(UTF_8)),
                evidence.get(0).required("contentHash").textValue());
        assertThat(evidence.get(1).has("contentHash")).isFalse();
        assertThat(evidence.get(2).has("contentHash")).isFalse();
        assertEquals(10, evidence.get(1).required("lineStart").asInt());
        assertEquals(10, evidence.get(2).required("lineStart").asInt());
        assertEquals(FileFactCache.contentHash("x".getBytes(UTF_8)),
                evidence.get(3).required("contentHash").textValue());
        assertEquals(FileFactCache.contentHash("y".getBytes(UTF_8)),
                evidence.get(4).required("contentHash").textValue());
        assertThat(evidence.toString()).doesNotContain("Δ", "private reason");
    }

    @Test
    void capCanDropOnlyOptionalMetadataAndStillRejectOversize() throws IOException {
        repeated(GEN, List.of(reference("one.post()", 10), reference("two.post()", 10)));
        byte[] full = incoming(false);
        var original = JSON.readTree(full);
        var first = (ObjectNode) original.at("/links/0/evidence/0");
        var second = (ObjectNode) original.at("/links/0/evidence/1");
        assertThat(first.remove("contentHash")).isNotNull();
        assertThat(second.remove("contentHash")).isNotNull();
        int minimum = JSON.writeValueAsBytes(original).length;
        assertThat(full.length).isGreaterThan(minimum);
        for (int cap : List.of(minimum, full.length - 1)) {
            var narrow = new IncomingEvidence(cap);
            byte[] reduced = narrow.read(root, store, GEN, List.of(TARGET.id()), "calls", false);
            assertEquals(minimum, reduced.length);
            assertEquals(original, JSON.readTree(reduced));
            assertThat(JSON.readTree(reduced).findValues("contentHash")).isEmpty();
            assertThat(new String(reduced, UTF_8)).doesNotContain("one.post", "two.post");
        }
        var tooSmall = new IncomingEvidence(minimum - 1);
        unavailable(() -> tooSmall.read(root, store, GEN, List.of(TARGET.id()), "calls", false));
        var exact = new IncomingEvidence(full.length);
        assertEquals(JSON.readTree(full), JSON.readTree(
                exact.read(root, store, GEN, List.of(TARGET.id()), "calls", false)));
    }

    @Test
    void overflowDuringSerializationRetainsAllOriginalReferences() throws IOException {
        var entries = IntStream.range(0, 256).mapToObj(i -> reference("r" + i + ".post()", 11)).toList();
        repeated(GEN, entries);
        byte[] full = incoming(false);
        var expected = JSON.readTree(full);
        var rows = expected.at("/links/0/evidence");
        assertEquals(256, rows.size());
        for (int i = 0; i < rows.size(); i++) {
            assertEquals(FileFactCache.contentHash(entries.get(i).snippet().getBytes(UTF_8)),
                    ((ObjectNode) rows.get(i)).remove("contentHash").textValue());
        }
        int cap = JSON.writeValueAsBytes(expected).length;
        assertThat(full.length - cap).isGreaterThan(20_000);
        var bounded = new IncomingEvidence(cap);
        byte[] reply = bounded.read(root, store, GEN, List.of(TARGET.id()), "calls", false);
        assertEquals(cap, reply.length);
        assertEquals(expected, JSON.readTree(reply));
        var tooSmall = new IncomingEvidence(cap - 1);
        unavailable(() -> tooSmall.read(root, store, GEN, List.of(TARGET.id()), "calls", false));
    }

    @Test
    void repeatedEvidenceDoesNotBypassIncrementalProofChecks() throws IOException {
        var pair = List.of(reference("debit.post()", 19), reference("credit.post()", 19));
        repeated(PRIOR, pair);
        unavailable(() -> incoming(false));
        var carried = JSON.readTree(incoming(true));
        assertEquals(PRIOR, carried.at("/links/0/generationId").asText());
        assertEquals(2, carried.at("/links/0/evidence").findValues("contentHash").size());
        assertThat(carried.toString()).doesNotContain("debit.post", "credit.post");
        var raw = loadJson(cache);
        var item = (ObjectNode) raw.required("entries").required(FILE).required("rawLinks")
                .required(0).required("evidence").required(1);
        item.put("snippet", "replacement.post()");
        writeJson(cache, raw.toString());
        var fresh = new IncomingEvidence();
        unavailable(() -> fresh.read(root, store, GEN, List.of(TARGET.id()), "calls", true));
    }

    private byte[] incoming(boolean incremental) {
        return reader.read(root, store, GEN, List.of(TARGET.id()), "calls", incremental);
    }


    private byte[] inventory() {
        return reader.read(root, store, GEN, List.of(), "inventory", false);
    }

    @Test
    void inventoryCarriesAllJavaHashesWithoutArtifactDetails() throws IOException {
        var original = incoming(false);
        var response = JSON.readTree(inventory());
        assertEquals(GEN, response.required("generation").textValue());
        assertEquals(JSON.readTree(original).get("digests"), response.required("digests"));
        assertEquals(JSON.readTree(original).get("rootHash"), response.required("rootHash"));
        assertEquals(JSON.valueToTree(Map.of(FILE, hash(CALLER), TARGET.sourceLocation(), hash(TARGET),
                OTHER.sourceLocation(), hash(OTHER))), response.required("files"));
        for (var field : List.of("artifacts", "links", "ids")) {
            assertEquals(JSON.createArrayNode(), response.required(field));
        }
        assertThat(response.toString()).doesNotContain("private", "java.method:", root.toString());
        assertThat(incoming(false)).containsExactly(original);
    }

    @Test
    void sourceWithNoArtifactsStillHasAnInventoryEntry() throws IOException {
        var extra = new FileFactEntry(hash(OTHER), List.of(), List.of(), List.of(), List.of());
        saveFacts(GEN, Map.of("src/Empty.java", extra, "src/skip.xml", extra));
        var response = JSON.readTree(inventory());
        assertEquals(JSON.valueToTree(Map.of("src/Empty.java", hash(OTHER))), response.required("files"));
    }

    @Test
    void inventoryRejectsMixedModesAndMismatchedPublication() {
        unavailable(() -> reader.read(root, store, GEN, List.of(TARGET.id()), "inventory", false));
        unavailable(() -> reader.read(root, store, GEN, List.of(), null, false));
        unavailable(() -> reader.read(root, store, GEN, List.of(), "calls", false));
        unavailable(() -> reader.read(root, store, PRIOR, List.of(), "inventory", false));
        saveFacts(PRIOR, Map.of(FILE, entry(CALLER, List.of())));
        unavailable(this::inventory);
    }

    @Test
    void inventoryNeverReturnsATruncatedPrefix() {
        byte[] body = inventory();
        var small = new IncomingEvidence(body.length - 1);
        unavailable(() -> small.read(root, store, GEN, List.of(), "inventory", false));
        var exact = new IncomingEvidence(body.length);
        assertThat(exact.read(root, store, GEN, List.of(), "inventory", false)).containsExactly(body);
    }

    @Test
    void inventoryCannotAcceptMissingEntriesAsEmpty() throws IOException {
        var contents = loadJson(cache);
        contents.remove("entries");
        writeJson(cache, contents.toString());
        unavailable(this::inventory);
    }

    @ParameterizedTest
    @ValueSource(strings = {"../Bad.java", "/root/Bad.java", "a//Bad.java", "b/./Bad.java", "a\\Bad.java"})
    void inventoryRefusesUnsafeJavaPaths(String bad) {
        saveFacts(GEN, Map.of(bad, entry(OTHER, List.of())));
        unavailable(this::inventory);
    }

    @Test
    void inventoryChecksHashesEvenForUnrelatedFiles() throws IOException {
        var contents = loadJson(cache);
        ((ObjectNode) contents.path("entries").path(OTHER.sourceLocation())).put("contentHash", "bad");
        writeJson(cache, contents.toString());
        unavailable(this::inventory);
    }

    private static void unavailable(Executable action) {
        var failure = assertThrowsExactly(IllegalArgumentException.class, action);
        assertEquals("evidence_unavailable", failure.getMessage());
    }

    private static void assertMethod(JsonNode row, Artifact expected) {
        assertEquals(expected.id(), row.required("id").textValue());
        assertEquals(expected.kind(), row.required("kind").textValue());
        assertEquals(expected.sourceLocation(), row.required("sourceLocation").textValue());
        assertEquals(expected.qualifiedName(), row.required("qualifiedName").textValue());
        assertEquals(expected.name(), row.required("name").textValue());
        assertEquals(PRODUCER, row.required("producer").textValue());
        assertEquals("artifacts-1", row.required("generationId").textValue());
        assertEquals(JSON.valueToTree(Map.of("testScope", expected.fields().get("testScope"))),
                row.required("fields"));
        assertEquals(1, row.required("evidence").size());
        JsonNode declaration = row.at("/evidence/0");
        assertEquals(expected.sourceLocation(), declaration.required("sourcePath").textValue());
        assertEquals(PRODUCER, declaration.required("producer").textValue());
        assertEquals(7, declaration.required("lineStart").intValue());
        assertEquals(26, declaration.required("lineEnd").intValue());
    }

    @Test
    void selectedTargetIncludesOnlyIncomingCallsAndTheirOwnFileHashes() throws IOException {
        byte[] bytes = incoming(false);
        JsonNode reply = JSON.readTree(bytes);
        assertEquals(7, reply.size());
        assertEquals(JSON.valueToTree(List.of(FileFactCache.contentHash(Files.readAllBytes(graph)).substring(7),
                FileFactCache.contentHash(Files.readAllBytes(cache)).substring(7))), reply.required("digests"));
        assertEquals(FileFactCache.contentHash(root.toString().getBytes(UTF_8)).substring(7),
                reply.required("rootHash").textValue());
        assertEquals(GEN, reply.required("generation").textValue());
        assertEquals(JSON.valueToTree(List.of(TARGET.id())), reply.required("ids"));
        assertEquals(JSON.valueToTree(Map.of(FILE, hash(CALLER), TARGET.sourceLocation(), hash(TARGET))),
                reply.required("files"));
        assertEquals(2, reply.required("artifacts").size());
        for (var row : reply.required("artifacts")) {
            assertMethod(row, row.required("id").asText().equals(TARGET.id()) ? TARGET : CALLER);
        }
        assertThat(reply.get("artifacts").findValuesAsText("id"))
                .containsExactlyInAnyOrder(TARGET.id(), CALLER.id());
        assertEquals(1, reply.required("links").size());
        JsonNode edge = reply.at("/links/0");
        assertEquals("proof-20", edge.required("id").textValue());
        assertEquals(CALLER.id(), edge.required("sourceId").textValue());
        assertEquals(TARGET.id(), edge.required("targetId").textValue());
        assertEquals("calls", edge.required("type").textValue());
        assertEquals("INFERRED", edge.required("confidence").textValue());
        assertEquals(PRODUCER, edge.required("producer").textValue());
        assertEquals(GEN, edge.required("generationId").textValue());
        assertEquals(JSON.valueToTree(PROOF), edge.required("fields"));
        assertEquals(2, edge.required("evidence").size());
        assertEquals(20, edge.at("/evidence/0/lineStart").intValue());
        assertEquals(21, edge.at("/evidence/0/lineEnd").intValue());
        assertEquals(11, edge.at("/evidence/1/lineStart").intValue());
        assertEquals(11, edge.at("/evidence/1/lineEnd").intValue());
        for (var site : edge.get("evidence")) {
            assertEquals(FILE, site.required("sourcePath").textValue());
            assertEquals(PRODUCER, site.required("producer").textValue());
            assertEquals("EXACT", site.required("confidence").textValue());
            assertEquals("EXACT_RANGE", site.required("precision").textValue());
        }
        assertThat(new String(bytes, UTF_8)).doesNotContain("private", "snippet", "reason",
                "searchableText", OTHER.id(), OTHER.sourceLocation(), hash(OTHER), root.toString());
    }

    @Test
    void samePublicationCanServeDisjointSelectionsWithoutRetainingPriorOutput() throws IOException {
        byte[] first = incoming(false);
        var ids = List.of(OTHER.id());
        JsonNode second = JSON.readTree(reader.read(root, store, GEN, ids, null, false));
        assertEquals(JSON.valueToTree(ids), second.required("ids"));
        assertEquals(JSON.createArrayNode(), second.required("links"));
        assertEquals(1, second.required("artifacts").size());
        assertMethod(second.at("/artifacts/0"), OTHER);
        assertEquals(JSON.valueToTree(Map.of(OTHER.sourceLocation(), hash(OTHER))), second.required("files"));
        assertEquals(JSON.readTree(first), JSON.readTree(incoming(false)));
    }

    @Test
    void noInboundLinksIsAnExplicitEmptyArray() throws IOException {
        JsonNode result = JSON.readTree(reader.read(root, store, GEN, List.of(CALLER.id()), "calls", false));
        assertEquals(JSON.createArrayNode(), result.required("links"));
        assertEquals(1, result.required("artifacts").size());
        assertMethod(result.at("/artifacts/0"), CALLER);
        assertEquals(JSON.valueToTree(Map.of(FILE, hash(CALLER))), result.required("files"));
    }

    @Test
    void unsupportedProducerIsNeverRewrittenAsJavaSource() throws IOException {
        JsonNode result = JSON.readTree(reader.read(root, store, GEN, List.of(OTHER.id()), "calls", false));
        assertEquals(1, result.required("links").size());
        assertEquals("other-plugin", result.at("/links/0/producer").textValue());
        assertEquals("HEURISTIC", result.at("/links/0/confidence").textValue());
        assertEquals(TARGET.id(), result.at("/links/0/sourceId").textValue());
        assertEquals(OTHER.id(), result.at("/links/0/targetId").textValue());
    }

    @Test
    void onlySelectedTargetOpensAnAdjacencyAndDeclarationIdsKeepRequestOrder() throws IOException {
        var opened = new ArrayList<String>();
        var boundedStore = new GraphSnapshotStore() {
            @Override public GraphSnapshot load(Path path) {
                GraphSnapshot real = super.load(path);
                return (GraphSnapshot) Proxy.newProxyInstance(GraphSnapshot.class.getClassLoader(),
                        new Class<?>[] {GraphSnapshot.class}, (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "artifacts", "linksUnboundedScan", "linksFrom", "neighborsOut", "neighborsIn" ->
                                        throw new AssertionError("Unexpected graph access " + method);
                                case "linksTo" -> opened.add((String) args[0]);
                            }
                            return method.invoke(real, args);
                        });
            }
        };
        var ids = List.of(OTHER.id(), CALLER.id(), TARGET.id());
        JsonNode declarations = JSON.readTree(reader.read(root, boundedStore, GEN, ids, null, false));
        assertEquals(JSON.valueToTree(ids), declarations.required("ids"));
        assertThat(declarations.required("artifacts").findValuesAsText("id")).containsExactlyInAnyOrderElementsOf(ids);
        assertEquals(JSON.createArrayNode(), declarations.required("links"));
        assertThat(opened).isEmpty();
        JsonNode result = JSON.readTree(reader.read(root, boundedStore, GEN, List.of(TARGET.id()), "calls", false));
        assertEquals("proof-20", result.at("/links/0/id").textValue());
        assertThat(opened).containsExactly(TARGET.id());
    }

    @Test
    void invalidRequestsCannotBeInterpretedAsEmptyWalks() {
        unavailable(() -> reader.read(root, store, GEN, List.of(), null, false));
        unavailable(() -> reader.read(root, store, GEN, List.of(" "), null, false));
        unavailable(() -> reader.read(root, store, GEN, List.of(CALLER.id(), CALLER.id()), null, false));
        unavailable(() -> reader.read(root, store, GEN, List.of(TARGET.id(), OTHER.id()), "calls", false));
        unavailable(() -> reader.read(root, store, GEN, List.of("java.method:demo.Unknown#post()"), "calls", false));
        unavailable(() -> reader.read(root, store, PRIOR, List.of(TARGET.id()), "calls", false));
    }

    @Test
    void eightHundredDistinctDeclarationsFitButAnotherRealIdIsRejected() throws IOException {
        var declarations = IntStream.rangeClosed(0, 800).mapToObj(i -> method("Ledger", "m" + i, false)).toList();
        var ids = declarations.stream().map(Artifact::id).toList();
        store.save(graph, store.build(GEN, GEN, declarations, List.of()));
        saveFacts(GEN, Map.of(TARGET.sourceLocation(), new FileFactEntry(hash(TARGET), declarations,
                List.of(), List.of(PRODUCER), ids)));
        List<String> valid = ids.subList(0, 800);
        var reply = JSON.readTree(reader.read(root, store, GEN, valid, null, false));
        assertEquals(JSON.valueToTree(valid), reply.required("ids"));
        assertThat(reply.required("artifacts").findValuesAsText("id")).containsExactlyInAnyOrderElementsOf(valid);
        assertEquals(1, reply.required("files").size());
        unavailable(() -> reader.read(root, store, GEN, ids, null, false));
    }

    @ParameterizedTest
    @ValueSource(ints = {10_000, 10_001})
    void visitLimitCountsOtherRelationsBeforeFiltering(int degree) throws IOException {
        List<Link> edges = new ArrayList<>();
        edges.add(site(GEN, 11, 11));
        // Distinct relation names keep these edges distinct through Link.merge.
        for (int i = 1; i < degree; i++) {
            edges.add(otherEdge(OTHER, TARGET, "references_" + i));
        }
        store.save(graph, store.build(GEN, GEN, METHODS, edges));
        assertEquals(degree, store.load(graph).linkCount());
        if (degree == 10_001) {
            unavailable(() -> incoming(false));
        } else {
            JsonNode result = JSON.readTree(incoming(false));
            assertEquals(1, result.required("links").size());
            assertEquals("proof-11", result.at("/links/0/id").textValue());
            assertThat(result.required("artifacts").findValuesAsText("id"))
                    .containsExactlyInAnyOrder(TARGET.id(), CALLER.id());
        }
    }

    private static ObjectNode loadJson(Path file) throws IOException {
        try (var input = new GZIPInputStream(Files.newInputStream(file))) {
            return (ObjectNode) JSON.readTree(input);
        }
    }

    private static void writeJson(Path file, String json) throws IOException {
        // Stored deflate blocks let equally long proof IDs produce equally long files.
        try (var output = new GZIPOutputStream(Files.newOutputStream(file)) {
            { def.setLevel(Deflater.NO_COMPRESSION); }
        }) {
            output.write(json.getBytes(UTF_8));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"artifacts", "links", "schemaVersion", "graphGenerationId", "artifactGenerationId"})
    void absentOrWrongGraphFieldIsNeverDefaulted(String field) throws IOException {
        var json = loadJson(graph);
        json.remove(field);
        writeJson(graph, json.toString());
        unavailable(() -> incoming(false));
        if (field.equals("artifacts") || field.equals("links")) {
            json.putObject(field);
        } else {
            json.put(field, PRIOR);
        }
        writeJson(graph, json.toString());
        unavailable(() -> incoming(false));
    }

    @Test
    void duplicateIdInUnselectedArtifactStillInvalidatesThePublication() throws IOException {
        var json = loadJson(graph);
        JsonNode duplicate = JSON.valueToTree(OTHER);
        ((ArrayNode) json.required("artifacts")).add(duplicate);
        writeJson(graph, json.toString());
        unavailable(() -> incoming(false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"cacheSchemaVersion", "ownerGenerationId"})
    void cacheHeaderMustIdentifyTheCurrentGenerationAndVersion(String key) throws IOException {
        var json = loadJson(cache);
        var header = (ObjectNode) json.required("header");
        header.remove(key);
        writeJson(cache, json.toString());
        unavailable(() -> incoming(false));
        header.put(key, PRIOR);
        writeJson(cache, json.toString());
        unavailable(() -> incoming(false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"graph-snapshot.json", "fact-cache.json.gz"})
    void duplicateKeysAndExtraRootValuesAreRejectedEvenWithValidFirstObject(String file) throws IOException {
        Path input = graph.resolveSibling(file);
        String json = loadJson(input).toString();
        String key = input.equals(graph) ? "graphGenerationId" : "ownerGenerationId";
        String property = "\"" + key + "\":\"" + GEN + "\"";
        assertThat(json).containsOnlyOnce(property);
        writeJson(input, json.replace(property, property + "," + property));
        unavailable(() -> incoming(false));
        writeJson(input, json + " {}");
        unavailable(() -> incoming(false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"header", "entries"})
    void cacheContainersAreRequiredObjects(String field) throws IOException {
        var json = loadJson(cache);
        json.remove(field);
        writeJson(cache, json.toString());
        unavailable(() -> incoming(false));
        json.putArray(field);
        writeJson(cache, json.toString());
        unavailable(() -> incoming(false));
    }

    @Test
    void membershipInAnotherFileCannotAuthorizeTheCallerOrSelectedTarget() throws IOException {
        var json = loadJson(cache);
        var entries = json.required("entries");
        var caller = (ObjectNode) entries.required(FILE);
        var target = (ObjectNode) entries.required(TARGET.sourceLocation());
        caller.putArray("artifactIds").add(TARGET.id());
        target.putArray("artifactIds").add(CALLER.id());
        writeJson(cache, json.toString());
        unavailable(() -> reader.read(root, store, GEN, List.of(TARGET.id()), null, false));
        target.putArray("artifactIds").add(TARGET.id());
        caller.putArray("artifactIds");
        ((ObjectNode) entries.required(OTHER.sourceLocation())).putArray("artifactIds")
                .add(OTHER.id()).add(CALLER.id());
        writeJson(cache, json.toString());
        unavailable(() -> incoming(false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"contentHash", "artifactIds"})
    void missingOrMalformedFileMetadataCannotSupportAClaim(String field) throws IOException {
        var json = loadJson(cache);
        var owner = (ObjectNode) json.required("entries").required(FILE);
        owner.remove(field);
        writeJson(cache, json.toString());
        unavailable(() -> incoming(false));
        owner.put(field, CALLER.id());
        writeJson(cache, json.toString());
        unavailable(() -> incoming(false));
    }

    @Test
    void carriedMultiSiteLinkRequiresAnIncrementalPublicationAndEveryReference() throws IOException {
        publishCalls(PRIOR);
        var json = loadJson(cache);
        var links = (ArrayNode) json.required("entries").required(FILE).required("rawLinks");
        assertEquals(2, links.size());
        links.remove(1);
        writeJson(cache, json.toString());
        unavailable(() -> incoming(true));
        publishCalls(PRIOR);
        JsonNode edge = JSON.readTree(incoming(true)).at("/links/0");
        assertEquals(PRIOR, edge.required("generationId").textValue());
        assertEquals("proof-20", edge.required("id").textValue());
        assertEquals(2, edge.required("evidence").size());
        assertEquals(20, edge.at("/evidence/0/lineStart").intValue());
        assertEquals(11, edge.at("/evidence/1/lineStart").intValue());
        assertThat(edge.toString()).doesNotContain("private");
        unavailable(() -> incoming(false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"sourceId", "targetId", "producer", "generationId", "type", "confidence", "id"})
    void rawProofOwnerCannotBeSubstituted(String field) throws IOException {
        publishCalls(PRIOR);
        var json = loadJson(cache);
        var first = (ObjectNode) json.required("entries").required(FILE).required("rawLinks").required(0);
        first.put(field, switch (field) {
            case "confidence" -> "EXACT";
            case "sourceId", "targetId" -> OTHER.id();
            default -> "replacement";
        });
        writeJson(cache, json.toString());
        unavailable(() -> incoming(true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"snippet", "reason", "fields"})
    void rawComparisonIncludesInformationOmittedFromTheReply(String field) throws IOException {
        publishCalls(PRIOR);
        var json = loadJson(cache);
        var second = json.required("entries").required(FILE).required("rawLinks").required(1);
        if (field.equals("fields")) {
            ((ObjectNode) second.required("fields")).put("notes", "changed unprojected field");
        } else {
            ((ObjectNode) second.at("/evidence/0")).put(field, "changed unprojected evidence");
        }
        writeJson(cache, json.toString());
        unavailable(() -> incoming(true));
    }

    @Test
    void matchingProofInTheWrongCacheEntryCannotRescueACarriedEdge() throws IOException {
        publishCalls(PRIOR);
        var json = loadJson(cache);
        var entries = json.required("entries");
        var caller = (ObjectNode) entries.required(FILE);
        var displaced = caller.remove("rawLinks");
        caller.putArray("rawLinks");
        ((ObjectNode) entries.required(OTHER.sourceLocation())).set("rawLinks", displaced);
        writeJson(cache, json.toString());
        unavailable(() -> incoming(true));
    }

    @Test
    void ordinaryGraphCacheCannotSeedAColdVerifiedReadWithAnEarlierProof() throws IOException {
        String current = loadJson(graph).toString();
        assertThat(current).contains("proof-20");
        writeJson(graph, current.replace("proof-20", "proof-99"));
        var time = Files.getLastModifiedTime(graph);
        long size = Files.size(graph);
        GraphSnapshot stale = store.load(graph);
        assertThat(stale.linksTo(TARGET.id())).extracting(Link::id).contains("proof-99");
        writeJson(graph, current);
        Files.setLastModifiedTime(graph, time);
        assertEquals(size, Files.size(graph));
        assertThat(store.load(graph)).isSameAs(stale);
        assertEquals("proof-20", JSON.readTree(incoming(false)).at("/links/0/id").textValue());
    }

    @ParameterizedTest
    @ValueSource(strings = {"graph-snapshot.json", "fact-cache.json.gz"})
    void driftInCompressedBytesAloneRejectsWarmReadThenOriginalRecovers(String file) throws IOException {
        Path input = graph.resolveSibling(file);
        var time = Files.getLastModifiedTime(input);
        byte[] bytes = Files.readAllBytes(input);
        JsonNode expected = JSON.readTree(incoming(false));
        var changed = bytes.clone();
        changed[4] ^= 1; // gzip MTIME only. Decompression and both generation checks still succeed.
        Files.write(input, changed);
        Files.setLastModifiedTime(input, time);
        assertEquals(bytes.length, Files.size(input));
        unavailable(() -> incoming(false));
        // A retry must not treat drifted bytes as a new publication.
        unavailable(() -> incoming(false));
        Files.write(input, bytes);
        Files.setLastModifiedTime(input, time);
        assertEquals(expected, JSON.readTree(incoming(false)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"graph-snapshot.json", "fact-cache.json.gz"})
    void failedColdReadCannotPoisonRecoveryOrMaskLaterRemoval(String file) throws IOException {
        Path input = graph.resolveSibling(file);
        byte[] bytes = Files.readAllBytes(input);
        Files.write(input, new byte[] {0x1f, (byte) 0x8b});
        unavailable(() -> incoming(false));
        Files.write(input, bytes);
        assertEquals("proof-20", JSON.readTree(incoming(false)).at("/links/0/id").textValue());
        Files.delete(input);
        unavailable(() -> incoming(false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"graph-snapshot.json", "fact-cache.json.gz"})
    void identicalBytesBehindASymbolicLinkAreRejectedEvenWhenWarm(String file) throws IOException {
        Path input = graph.resolveSibling(file);
        JsonNode expected = JSON.readTree(incoming(false));
        Path displaced = Files.move(input, root.resolve(file));
        Files.createSymbolicLink(input, displaced);
        unavailable(() -> incoming(false));
        Files.delete(input);
        Files.move(displaced, input);
        assertEquals(expected, JSON.readTree(incoming(false)));
    }

    @Test
    void symlinkedIndexDirectoryIsNotAValidSourceOfProof() throws IOException {
        Path workspace = graph.getParent();
        Path moved = Files.move(workspace, root.resolve("linked"));
        Files.createSymbolicLink(workspace, moved);
        unavailable(() -> incoming(false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"graph-snapshot.json", "fact-cache.json.gz"})
    void oversizedCompressedInputIsRefusedBeforeOpeningTheGraph(String file) throws IOException {
        Path input = graph.resolveSibling(file);
        try (var channel = Files.newByteChannel(input, StandardOpenOption.WRITE)) {
            channel.position(192L * 1024 * 1024);
            channel.write(ByteBuffer.wrap(new byte[] {0}));
        }
        assertEquals(192L * 1024 * 1024 + 1, Files.size(input));
        var guard = new GraphSnapshotStore() {
            @Override public GraphSnapshot load(Path path) {
                throw new AssertionError("Oversized input reached the graph loader");
            }
        };
        unavailable(() -> reader.read(root, guard, GEN, List.of(TARGET.id()), "calls", false));
    }

    private static ObjectNode firstProof(JsonNode links) {
        for (var link : links) {
            if ("proof-20".equals(link.required("id").asText())) return (ObjectNode) link;
        }
        throw new AssertionError("Missing fixture call");
    }

    @ParameterizedTest
    @ValueSource(strings = {"dangling", "conflicting"})
    void loaderMustNotOmitOrCombineSerializedLinks(String mutation) throws IOException {
        byte[] original = Files.readAllBytes(graph);
        var json = loadJson(graph);
        var links = (ArrayNode) json.required("links");
        ObjectNode call = firstProof(links);
        if ("dangling".equals(mutation)) {
            call.put("sourceId", "java.method:Missing#caller()");
        } else {
            var duplicate = call.deepCopy().put("id", "proof-23");
            ((ObjectNode) duplicate.required("fields")).putArray("candidateIds").add(OTHER.id());
            var extra = ((ObjectNode) call.at("/evidence/0")).deepCopy().put("lineStart", 23).put("lineEnd", 23);
            duplicate.putArray("evidence").add(extra);
            links.add(duplicate);
        }
        writeJson(graph, json.toString());
        unavailable(() -> incoming(false));
        Files.write(graph, original);
        assertEquals(2, JSON.readTree(incoming(false)).at("/links/0/evidence").size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"graph", "cache", "declaration"})
    void proofScalarsMustNotBeCoercedByBinding(String origin) throws IOException {
        publishCalls(PRIOR);
        Path input = "cache".equals(origin) ? cache : graph;
        byte[] original = Files.readAllBytes(input);
        for (String field : List.of("precision", "confidence", "lineStart", "lineEnd", "producer")) {
            Files.write(input, original);
            var json = loadJson(input);
            JsonNode record = switch (origin) {
                case "cache" -> json.required("entries").required(FILE).at("/rawLinks/0");
                case "graph" -> firstProof(json.required("links"));
                default -> json.at("/artifacts/0");
            };
            ObjectNode item = (ObjectNode) record.at("/evidence/0");
            switch (field) {
                case "precision", "confidence" -> item.put(field, 0);
                case "lineStart" -> item.put(field, item.required(field).intValue() + 0.5);
                case "lineEnd" -> item.put(field, item.required(field).asText());
                default -> item.put(field, " " + item.required(field).asText());
            }
            writeJson(input, json.toString());
            unavailable(() -> incoming(true));
        }
        Files.write(input, original);
        assertEquals("proof-20", JSON.readTree(incoming(true)).at("/links/0/id").textValue());
    }

    @Test
    void expandedLimitAppliesToValidGzipEvenWhenOnlyWhitespaceOverflows() throws IOException {
        byte[] original = Files.readAllBytes(graph);
        byte[] body = loadJson(graph).toString().getBytes(UTF_8);
        byte[] spaces = new byte[65536];
        java.util.Arrays.fill(spaces, (byte) ' ');
        long padding = 512L * 1024 * 1024 + 1 - body.length;
        try (var out = new GZIPOutputStream(Files.newOutputStream(graph), spaces.length) {
            { def.setLevel(Deflater.BEST_SPEED); }
        }) {
            out.write(body);
            while (padding > 0) {
                int n = (int) Math.min(spaces.length, padding);
                out.write(spaces, 0, n);
                padding -= n;
            }
        }
        assertThat(Files.size(graph)).isLessThan(192L * 1024 * 1024);
        var guard = new GraphSnapshotStore() {
            @Override public GraphSnapshot load(Path path) {
                throw new AssertionError("Expanded input reached the graph loader");
            }
        };
        unavailable(() -> reader.read(root, guard, GEN, List.of(TARGET.id()), "calls", false));
        Files.write(graph, original);
        assertEquals("proof-20", JSON.readTree(incoming(false)).at("/links/0/id").textValue());
    }

    @Test
    void newPublicationCanReplaceBothCachesAndReturnDifferentEvidence() throws IOException {
        assertEquals("proof-20", JSON.readTree(incoming(false)).at("/links/0/id").textValue());
        String generation = "publication-3";
        Link replacement = site(generation, 18, 19);
        store.save(graph, store.build(generation, generation, METHODS, List.of(replacement)));
        String digest = FileFactCache.contentHash("new caller".getBytes(UTF_8));
        FileFactEntry revised = new FileFactEntry(digest, List.of(CALLER), List.of(replacement),
                List.of(PRODUCER), List.of(CALLER.id()));
        saveFacts(generation, Map.of(FILE, revised, TARGET.sourceLocation(), entry(TARGET, List.of()),
                OTHER.sourceLocation(), entry(OTHER, List.of())));
        var reply = JSON.readTree(reader.read(root, store, generation, List.of(TARGET.id()), "calls", true));
        assertEquals(generation, reply.required("generation").textValue());
        assertEquals("proof-18", reply.at("/links/0/id").textValue());
        assertEquals(1, reply.at("/links/0/evidence").size());
        assertEquals(18, reply.at("/links/0/evidence/0/lineStart").intValue());
        assertEquals(19, reply.at("/links/0/evidence/0/lineEnd").intValue());
        assertEquals(digest, reply.required("files").required(FILE).textValue());
        unavailable(() -> incoming(false));
    }

    @Test void typedReaderSharesValidatedPublicationAndBoundsDirection() {
        var view=reader.typed(root,store,GEN,false);
        assertThat(view.artifact(CALLER.id()).evidence()).isEqualTo(CALLER.evidence());
        assertThat(view.artifact(CALLER.id()).searchableText()).isEmpty();
        assertThat(view.artifact(TARGET.id()).fields()).isEqualTo(TARGET.fields());
        assertThat(view.artifacts()).extracting(Artifact::id).containsExactlyInAnyOrderElementsOf(METHODS.stream().map(Artifact::id).toList());
        var calls=view.incoming(TARGET.id(),"calls");
        assertThat(calls).hasSize(1);
        assertThat(calls.getFirst().sourceId()).isEqualTo(CALLER.id());
        assertThat(calls.getFirst().targetId()).isEqualTo(TARGET.id());
        assertThat(calls.getFirst().evidence()).hasSize(2);
        assertThat(view.incoming(CALLER.id(),"calls")).isEmpty();
        assertThat(view.incoming(TARGET.id(),"reads")).hasSize(1);
        assertThat(view.incoming(OTHER.id(),"calls")).hasSize(1);
        assertThat(reader.read(root,store,GEN,List.of(TARGET.id()),"calls",false)).isNotEmpty();
        publishCalls("older");
        assertThrowsExactly(IllegalArgumentException.class,()->reader.typed(root,store,GEN,true));
        assertThrowsExactly(IllegalArgumentException.class,()->reader.typed(root,store,GEN,true));
        reader.clear();
        var reloaded=reader.typed(root,store,GEN,true);
        assertThat(reloaded.incoming(TARGET.id(),"calls").getFirst().generationId()).isEqualTo("older");
        assertThrowsExactly(IllegalArgumentException.class,()->reader.typed(root,store,GEN,false).incoming(TARGET.id(),"calls"));
    }

    @Test void typedReaderRequiresAllCarriedProofsAndFileMembership() {
        publishCalls("old");
        saveFacts(GEN, Map.of(FILE,entry(CALLER,List.of(site("old",20,21))),
                TARGET.sourceLocation(),entry(TARGET,List.of())));
        var view=reader.typed(root,store,GEN,true);
        assertThrowsExactly(IllegalArgumentException.class,()->view.incoming(TARGET.id(),"calls"));
        assertThrowsExactly(IllegalArgumentException.class,()->view.artifact(OTHER.id()));
        assertThrowsExactly(IllegalArgumentException.class,()->view.artifact("java.method:ghost"));
        assertThrowsExactly(IllegalArgumentException.class,()->reader.typed(root,store,"foreign",true));
    }

    @Test void evidenceCapacityIsRefusalNotAnEmptyOrPartialPage() {
        var one=site(GEN,10,10);
        var refs=java.util.Collections.nCopies(10001,one.evidence().getFirst());
        var flood=new Link(one.id(),one.sourceId(),one.targetId(),one.type(),one.confidence(),one.reason(),
                one.fields(),one.producer(),GEN,refs);
        store.save(graph,store.build(GEN,GEN,METHODS,List.of(flood)));
        var view=reader.typed(root,store,GEN,false);
        assertThrowsExactly(IllegalArgumentException.class,()->view.incoming(TARGET.id(),"calls"));
        assertThat(view.incoming(TARGET.id(),"reads")).isEmpty();
    }

    @Test void missingAndNonBooleanScopeCannotAuthorizeAnyCaller() {
        for(Map<String,Object> fields:List.<Map<String,Object>>of(Map.of(),Map.of("testScope","false"),Map.of("testScope",1))) {
            var a=CALLER;
            var unknown=new Artifact(a.id(),a.kind(),a.module(),a.name(),a.qualifiedName(),a.summary(),
                    a.searchableText(),a.sourceLocation(),fields,a.producer(),a.generationId(),a.evidence());
            var one=site(GEN,10,10);
            store.save(graph,store.build(GEN,GEN,List.of(unknown,TARGET),List.of(one)));
            reader.clear();
            var view=reader.typed(root,store,GEN,false);
            var tree=new ReferenceTree(GEN,"pin",Map.of(FILE,"text"));
            for(String scope:List.of("tests","production","all")) {
                var result=AgentCallers.verify(tree,view,null,TARGET,scope);
                assertThat(result.sites).as(scope).isEmpty();
                assertThat(result.unresolved).as(scope).isOne();
            }
        }
    }

    @Test void boundOnIncomingEdgesIncludesUnsupportedRelations() {
        var many=new ArrayList<Artifact>();
        var links=new ArrayList<Link>();
        many.add(TARGET);
        for(int i=0;i<10001;i++) {
            var source=method("User"+i,"invoke",true);
            many.add(source);
            links.add(new Link("id-"+i,source.id(),TARGET.id(),"reads",Confidence.HEURISTIC,
                    "context",Map.of(),"other",GEN,List.of(range(source.sourceLocation(),8,9))));
        }
        store.save(graph,store.build(GEN,GEN,many,links));
        var view=reader.typed(root,store,GEN,false);
        assertThrowsExactly(IllegalArgumentException.class,()->view.incoming(TARGET.id(),"calls"));
        assertThrowsExactly(IllegalArgumentException.class,()->view.incoming(TARGET.id(),"reads"));
        assertThrowsExactly(IllegalArgumentException.class,()->view.service(TARGET.id(),"calls",false));
        var impact=new ServiceImpact();
        var visits=new java.util.concurrent.atomic.AtomicInteger();
        var limited=view.service(TARGET.id(),"reads",false,()->{
            visits.incrementAndGet();
            return impact.reserve(false);
        });
        assertThat(limited).isEmpty();
        assertThat(visits.get()).isEqualTo(4097);
        assertThat(impact.limits).containsExactly("graph_limit");
        var prior=new ServiceImpact();
        var lead=new ServiceImpact.Lead("GET","/ok","endpoint","web","api","site","EXACT",null);
        prior.offer(lead);
        assertThat(prior.links(view,TARGET.id(),"reads",false)).isEmpty();
        assertThat(prior.leads).containsExactly(lead);
        assertThat(prior.limits).containsExactly("graph_limit");
        assertThat(prior.links(view,TARGET.id(),"reads",false)).isEmpty();
        var rejected=new java.util.concurrent.atomic.AtomicInteger();
        assertThat(view.service(TARGET.id(),"calls",false,()->rejected.incrementAndGet()<=1)).isEmpty();
        assertThat(rejected.get()).isEqualTo(2);
        assertThat(view.incoming(many.getLast().id(),"calls")).isEmpty();
    }

    @Test void outgoingChecksDirectionAndRequiresEveryCarriedOccurrence() {
        var view=reader.typed(root,store,GEN,false);
        assertThat(view.outgoing(CALLER.id(),"calls",false)).hasSize(1);
        assertThat(view.outgoing(CALLER.id(),"calls",false)).isEqualTo(view.incoming(TARGET.id(),"calls"));
        assertThat(view.outgoing(TARGET.id(),"calls",false).getFirst().targetId()).isEqualTo(OTHER.id());
        assertThat(view.outgoing(TARGET.id(),"reads",false)).isEmpty();
        assertThat(view.outgoing(OTHER.id(),"reads",false)).hasSize(1);
        assertThat(view.outgoing(OTHER.id(),"calls",false)).isEmpty();
        reader.clear();
        publishCalls("earlier");
        var old=reader.typed(root,store,GEN,false);
        assertThrowsExactly(IllegalArgumentException.class,()->old.outgoing(CALLER.id(),"calls",false));
        var reused=reader.typed(root,store,GEN,true);
        assertThat(reused.outgoing(CALLER.id(),"calls",false).getFirst().evidence()).hasSize(2);
        assertThat(reused.outgoing(CALLER.id(),"calls",false)).isEqualTo(reused.incoming(TARGET.id(),"calls"));
        reader.clear();
        saveFacts(GEN,Map.of(FILE,entry(CALLER,List.of(site("earlier",20,21))),
                TARGET.sourceLocation(),entry(TARGET,List.of())));
        var missing=reader.typed(root,store,GEN,true);
        assertThrowsExactly(IllegalArgumentException.class,()->missing.outgoing(CALLER.id(),"calls",false));
    }
    private Map<String,Object> indexed(Artifact start,Artifact a,Artifact b,int line,List<Token> tokens) {
        var tree=new ReferenceTree(GEN,"pin",Map.of(FILE,"caller",TARGET.sourceLocation(),"target",
                OTHER.sourceLocation(),"other"));
        var view=reader.typed(root,store,GEN,false);
        var provider=new io.effective.retrieval.core.api.plugin.InvocationProvider() {
            public int methodLine(Artifact method,String source) {
                assertThat(source).isIn("caller","target","other");
                return line;
            }
            public List<Token> invocations(Artifact source,String body,Artifact target,Link edge) {
                assertThat(source.id()).isEqualTo(CALLER.id());
                assertThat(target.id()).isEqualTo(TARGET.id());
                assertThat(edge.type()).isEqualTo("calls");
                assertThat(body).isEqualTo("caller");
                return tokens;
            }
        };
        var goals=List.of(a.id(),b.id());
        return new IndexedCallRoute().acquire(tree,view,provider,start.id(),goals);
    }

    @Test void checkedOutgoingRouteStagesAllTokensAndPreservesOriginalConfidence() {
        var result=indexed(CALLER,TARGET,OTHER,7,List.of(new Token(0,20,3),new Token(1,11,5)));
        assertThat(result).containsEntry("status","tied");
        assertThat(result).containsEntry("generation",GEN);
        assertThat(result).containsEntry("distance",1);
        assertThat(result.toString()).doesNotContain("private");
        var observations=(List<?>)result.get("observations");
        assertThat(observations).hasSize(2);
        assertThat(((Map<?,?>)observations.getFirst()).get("line")).isEqualTo(11);
        assertThat(((Map<?,?>)observations.getLast()).get("line")).isEqualTo(20);
        for(var item:observations) {
            var row=(Map<?,?>)item;
            assertThat(row.get("proof")).isEqualTo("proof-20");
            assertThat(row.get("confidence")).isEqualTo("INFERRED");
            assertThat(row.get("path")).isEqualTo(FILE);
            assertThat(row.get("caller")).isEqualTo(CALLER.id());
            assertThat(row.get("callee")).isEqualTo(TARGET.id());
        }
    }

    @Test void invalidEvidenceIndexNeverContributesEvenOnePartialSite() {
        var good=new Token(0,20,3);
        for(var tokens:List.of(List.<Token>of(),List.of(good),List.of(good,new Token(0,11,1)),
                List.of(good,new Token(2,11,3)),List.of(good,new Token(-1,11,3)),
                List.of(good,new Token(1,0,3)),List.of(good,new Token(1,11,0)))) {
            var reply=indexed(CALLER,TARGET,OTHER,7,tokens);
            assertThat(reply).containsEntry("status","incomplete");
            assertThat(reply).containsEntry("observations",List.of());
            assertThat(reply).doesNotContainKeys("distance","winner","path");
            assertThat(reply.get("limits").toString()).contains("unverified_call");
        }
    }

    @Test void nonMethodProofCannotProveAbsenceAndUnrelatedEdgesAreIgnored() {
        var heuristic=indexed(TARGET,CALLER,OTHER,7,List.of());
        assertThat(heuristic).containsEntry("status","incomplete");
        assertThat(heuristic).containsEntry("observations",List.of());
        assertThat(heuristic).doesNotContainKeys("winner","path","distance");
        var unrelated=indexed(OTHER,CALLER,TARGET,7,List.of());
        assertThat(unrelated).containsEntry("status","absent");
        assertThat(unrelated).containsEntry("observations",List.of());
        assertThat(unrelated).containsEntry("sourceComplete",false);
        var missing=indexed(OTHER,CALLER,method("No","go",true),7,List.of());
        assertThat(missing).containsEntry("error","target_not_found");
        assertThat(missing).doesNotContainKeys("generation","observations");
        var invalid=indexed(CALLER,TARGET,OTHER,0,List.of());
        assertThat(invalid).containsEntry("error","target_not_found");
        assertThat(invalid).doesNotContainKeys("generation","observations");
    }

    @Test void exactIndexedSelectorShapeNeverAcceptsARepeatedId() {
        var args=new LinkedHashMap<String,Object>();
        args.put("indexedRoute",true);
        args.put("start",CALLER.id());
        assertThat(IndexedCallRoute.valid(args)).isFalse();
        args.put("goals",List.of(TARGET.id(),OTHER.id()));
        assertThat(IndexedCallRoute.valid(args)).isTrue();
        for(var pair:List.of(List.of(TARGET.id(),TARGET.id()),List.of(CALLER.id(),TARGET.id()),
                List.of(TARGET.id(),CALLER.id()),List.of("private",TARGET.id()),List.of(TARGET.id(),"private"))) {
            args.put("goals",pair);
            assertThat(IndexedCallRoute.valid(args)).isFalse();
        }
    }

    @Test void outgoingUnrelatedLinksConsumeTheRouteBudgetBeforeFiltering() {
        var links=new ArrayList<Link>();
        links.add(site(GEN,11,11));
        for (int i=0;i<4096;i++) links.add(otherEdge(CALLER,OTHER,"references_"+i));
        store.save(graph,store.build(GEN,GEN,METHODS,links));
        assertThat(store.load(graph).linkCount()).isEqualTo(4097);
        var result=indexed(CALLER,TARGET,OTHER,7,List.of(new Token(0,11,3)));
        assertThat(result).containsEntry("status","incomplete");
        assertThat(result).containsEntry("truncated",true);
        assertThat(result.get("limits").toString()).isEqualTo("[edge_limit]");
        assertThat(result).containsEntry("observations",List.of());
        assertThat(result).doesNotContainKeys("winner","path","distance");
    }

    @Test void earlierConflictRemovedEvenIfLaterBatchFails() {
        var tree=new ReferenceTree(GEN,"pin",Map.of(FILE,"caller",TARGET.sourceLocation(),"target",
                OTHER.sourceLocation(),"other"));
        var view=reader.typed(root,store,GEN,false);
        var route=new IndexedCallRoute();
        var provider=new io.effective.retrieval.core.api.plugin.InvocationProvider() {
            public int methodLine(Artifact method,String source) { return 7; }
            public List<Token> invocations(Artifact caller,String body,Artifact target,Link edge) {
                assertThat(edge.evidence()).hasSize(2);
                return List.of(new Token(0,20,3));
            }
        };
        var result=route.search(GEN,"begin",List.of(TARGET.id(),OTHER.id()),id->{
            if (id.equals("begin")) return List.of(
                    new IndexedCallRoute.Site(id,CALLER.id(),"contested","EXACT",FILE,20,3),
                    new IndexedCallRoute.Site(id,CALLER.id(),"independent","EXACT",FILE,21,3));
            return route.collect(id,view,tree,provider);
        });
        assertThat(result).containsEntry("status","incomplete");
        assertThat(result).doesNotContainKeys("winner","distance","path");
        assertThat(result.get("limits").toString()).isEqualTo("[site_conflict]");
        var kept=(List<?>)result.get("observations");
        assertThat(kept).hasSize(1);
        var witness=(Map<?,?>)kept.getFirst();
        assertThat(witness.get("proof")).isEqualTo("independent");
        assertThat(witness.get("ordinal")).isEqualTo(0);
        assertThat(witness.get("line")).isEqualTo(21);
        assertThat(result.toString()).doesNotContain("contested");
    }
}
