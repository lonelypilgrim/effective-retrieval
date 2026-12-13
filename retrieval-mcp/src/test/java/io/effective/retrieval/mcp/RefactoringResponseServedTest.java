package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.validate.ValidationResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.ValidateRefactoringTool;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Constructed, persisted facts -> real service/tool -> actual MCP content text; no source-extraction claim. */
class RefactoringResponseServedTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final int LIMIT = 262_144;
    static final String SUBJECT = "java.method:pkg.C#m()";
    static final String GENERATION = "generation-425";
    @TempDir Path root;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void anIndivisibleKnownFindingNeverBecomesSuccessfulSafe(boolean confirmed) throws Exception {
        try (Fixture fixture = callers(root, 1, 0, "dir/".repeat(70_000) + "C.java", confirmed)) {
            ValidationResult result = fixture.result();
            assertThat(result.safe()).as("byte loss must not manufacture SAFE").isFalse();
            assertThat(result.ok()).isFalse();
            String text = fixture.text();
            JsonNode out = JSON.readTree(text);
            assertRefusal(out, confirmed ? "BREAKING" : "REVIEW", 1, 0, "first_finding_too_large");
            assertThat(out.path("knownSummary").path("byDomain").path("java.caller").asInt()).isEqualTo(1);
            assertThat(out.path("missingEvidenceCount").asInt(-1)).isZero();
            assertThat(bytes(text)).isLessThanOrEqualTo(LIMIT);
            assertThat(text).isEqualTo(ResponseJson.toJson(ValidateRefactoringTool.toPayload(result)));
        }
    }

    @Test
    void missingEvidenceEnvelopeCannotEraseFiftyKnownBreakages() throws Exception {
        try (Fixture fixture = callers(root, 50, 1800, null, true)) {
            ValidationResult result = fixture.result();
            assertThat(result.safe()).isFalse();
            String text = fixture.text();
            JsonNode out = JSON.readTree(text);
            assertRefusal(out, "BREAKING", 50, 0, "envelope_too_large");
            assertThat(out.path("knownSummary").path("byDomain").path("java.caller").asInt()).isEqualTo(50);
            assertThat(out.path("missingEvidenceCount").asInt()).isEqualTo(50);
            assertThat(out.has("missingEvidence")).isFalse();
            assertThat(out.path("delivery").path("omittedFields").toString()).contains("missingEvidence");
            assertThat(bytes(text)).isLessThanOrEqualTo(LIMIT);
            assertThat(text).isEqualTo(ResponseJson.toJson(ValidateRefactoringTool.toPayload(result)));
        }
    }

    @Test
    void realPartialPreservesWholeOrderedFindingsAndCapAccounting() throws Exception {
        try (Fixture fixture = longSignatures(root)) {
            String text = fixture.text();
            JsonNode out = JSON.readTree(text);
            List<JsonNode> expected = new ArrayList<>();
            for (int i = 0; i < 51; i++) {
                Map<String, Object> row = new java.util.LinkedHashMap<>();
                row.put("domain", "java.caller"); row.put("severity", "BREAKING"); row.put("confidence", "EXACT");
                row.put("dependentId", longId(i)); row.put("dependentKind", "java.method"); row.put("linkType", "calls");
                row.put("evidence", Map.of("sourcePath", "src/D" + i + ".java", "lineStart", 2, "lineEnd", 8));
                row.put("note", "a bytecode-confirmed (compiler-grade EXACT) caller is auto-BREAKING — the change definitely breaks that exact call site; an INFERRED/HEURISTIC caller stays REVIEW (the graph cannot be certain the call resolves to this method).");
                row.put("remediation", "update the calling site.");
                expected.add(JSON.valueToTree(row));
            }
            expected.sort(java.util.Comparator.comparing(row -> row.path("dependentId").asText()));
            expected = new ArrayList<>(expected.subList(0, 50));
            int keep = out.path("findings").size();
            assertThat(keep).isBetween(1, 49);
            assertThat(FactResponseBounderTest.expanded(out, "findings")).containsExactlyElementsOf(expected.subList(0, keep));
            assertThat(out.path("summary").path("byDomain").path("java.caller").asInt()).isEqualTo(keep);
            assertThat(out.path("summary").path("bySeverity").path("BREAKING").asInt()).isEqualTo(keep);
            assertThat(out.path("delivery").path("materializedFindings").asInt()).isEqualTo(50);
            assertThat(out.path("delivery").path("byteOmittedCount").asInt()).isEqualTo(50 - keep);
            assertThat(out.path("delivery").path("capOmittedCount").asInt()).isEqualTo(1);
            assertThat(out.path("omittedCount").asInt()).isEqualTo(51 - keep);
            assertThat(out.path("followupHandle").asText()).contains(expected.get(49).path("dependentId").asText());
            assertThat(out.path("findingsDefaults").path("evidence").isMissingNode()).isTrue();
            assertThat(RefactoringResponseSchemaTest.matches(out)).isTrue();
            assertThat(bytes(text)).isLessThanOrEqualTo(LIMIT);
            assertThat(text).isEqualTo(ResponseJson.toJson(ValidateRefactoringTool.toPayload(fixture.result())));
            // Independently enumerate every larger complete prefix, retaining the same honesty envelope.
            for (int n = keep + 1; n <= 50; n++) {
                ObjectNode candidate = ((ObjectNode) out).deepCopy();
                candidate.remove("findingsDefaults"); candidate.set("findings", JSON.valueToTree(expected.subList(0, n)));
                candidate.put("omittedCount", 51 - n);
                ((ObjectNode) candidate.path("summary").path("byDomain")).put("java.caller", n);
                ((ObjectNode) candidate.path("summary").path("bySeverity")).put("BREAKING", n);
                ((ObjectNode) candidate.path("delivery")).put("returnedFindings", n).put("byteOmittedCount", 50 - n);
                Map<?, ?> map = JSON.convertValue(candidate, Map.class);
                assertThat(bytes(ResponseJson.toJson(map))).as("larger complete prefix %s", n).isGreaterThan(LIMIT);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {262144, 262145})
    void exactProductionBoundaryUsesActualInnerTextBytes(int target) throws Exception {
        Boundary boundary = boundary(root, target);
        assertThat(bytes(boundary.originalText())).isEqualTo(target);
        try (Fixture fixture = callers(root.resolve("boundary"), 1, 0, boundary.path(), true)) {
            String text = fixture.text();
            JsonNode out = JSON.readTree(text);
            assertThat(bytes(text)).isLessThanOrEqualTo(LIMIT);
            if (target == LIMIT) {
                assertThat(text).isEqualTo(boundary.originalText());
                assertThat(out.path("overall").asText()).isEqualTo("BREAKING");
                assertThat(out.has("delivery")).isFalse();
            } else {
                assertRefusal(out, "BREAKING", 1, 0, "first_finding_too_large");
            }
            assertThat(RefactoringResponseSchemaTest.matches(out)).isTrue();
        }
    }

    static Boundary boundary(Path root, int target) throws Exception {
        ObjectNode original;
        try (Fixture small = callers(root.resolve("small"), 1, 0, "x", true)) {
            original = (ObjectNode) JSON.readTree(small.text());
            assertThat(original.path("findings").size()).isEqualTo(1);
            assertThat(original.has("delivery")).isFalse();
        }
        int overhead = bytes(JSON.writeValueAsString(original)) - 1;
        String path = "x".repeat(target - overhead);
        ((ObjectNode) original.path("findings").get(0).path("evidence")).put("sourcePath", path);
        // ASCII path growth is independent of packing and leaves every other producer value fixed.
        String originalText = JSON.writeValueAsString(original);
        assertThat(bytes(originalText)).isEqualTo(target);
        return new Boundary(path, originalText);
    }

    record Boundary(String path, String originalText) { }

    static String longId(int i) {
        return "java.method:pkg.D" + i + "#m(" + String.join(",", java.util.Collections.nCopies(200,
                "java.util.concurrent.atomic.AtomicInteger")) + ")";
    }

    static Fixture longSignatures(Path root) {
        List<Artifact> artifacts = new ArrayList<>(); List<Link> links = new ArrayList<>();
        artifacts.add(artifact(SUBJECT, "java.method", "src/C.java"));
        for (int i = 0; i < 51; i++) {
            artifacts.add(artifact(longId(i), "java.method", "src/D" + i + ".java"));
            links.add(call("call:" + i, longId(i), "src/D" + i + ".java", true));
        }
        return persist(root, artifacts, links);
    }

    static void assertRefusal(JsonNode out, String risk, int count, int capped, String reason) {
        assertThat(out.path("status").asText()).isEqualTo("validate_refactoring.delivery_refused");
        assertThat(out.path("knownOverall").asText()).isEqualTo(risk);
        assertThat(out.path("knownSummary").path("bySeverity").path(risk).asInt()).isEqualTo(count);
        assertThat(out.path("findingsTruncated").asBoolean()).isTrue();
        assertThat(out.path("omittedCount").asInt(-1)).isEqualTo(count + capped);
        JsonNode delivery = out.path("delivery");
        assertThat(delivery.path("reason").asText()).isEqualTo(reason);
        assertThat(delivery.path("materializedFindings").asInt(-1)).isEqualTo(count);
        assertThat(delivery.path("returnedFindings").asInt(-1)).isZero();
        assertThat(delivery.path("byteOmittedCount").asInt(-1)).isEqualTo(count);
        assertThat(delivery.path("capOmittedCount").asInt(-1)).isEqualTo(capped);
        for (String field : List.of("overall", "findings", "summary", "followupHandle", "resultHandle", "nextCursor"))
            assertThat(out.has(field)).as(field).isFalse();
    }

    static Fixture callers(Path root, int count, int idPadding, String evidencePath, boolean confirmed) {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        artifacts.add(artifact(SUBJECT, "java.method", "src/C.java"));
        for (int i = 0; i < count; i++) {
            String caller = "java.method:pkg.D%03d".formatted(i) + "界".repeat(idPadding) + "#m()";
            artifacts.add(artifact(caller, "java.method", "src/D" + i + ".java"));
            links.add(call("call:" + i, caller, evidencePath, confirmed));
        }
        return persist(root, artifacts, links);
    }

    static Link call(String id, String caller, String evidencePath, boolean confirmed) {
        Evidence evidence = new Evidence("refactoring-fixture", evidencePath, 2, 8, "call", "fixture", Confidence.EXACT);
        return new Link(id, caller, SUBJECT, "calls", confirmed ? Confidence.EXACT : Confidence.INFERRED,
                "calls", confirmed ? Map.of("resolutionStrategy", "bytecode-confirmed", "targetPrecision", "bytecode-confirmed") : Map.of(),
                "refactoring-fixture", GENERATION, List.of(evidence));
    }

    static Artifact artifact(String id, String kind, String path) {
        String qualified = id.substring(id.indexOf(':') + 1);
        String name = qualified.substring(qualified.lastIndexOf('.') + 1);
        Evidence evidence = new Evidence("refactoring-fixture", path, 1, 3, "declaration", "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qualified, "declaration", "declaration", path + ":1",
                Map.of(), "refactoring-fixture", GENERATION, List.of(evidence));
    }

    static Fixture persist(Path root, List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        try {
            lucene.index(artifacts, GENERATION);
            GraphSnapshotStore store = new GraphSnapshotStore();
            store.save(IndexingCoordinator.graphSnapshotPath(root), store.build(GENERATION, GENERATION, artifacts, links));
            IndexingManifestStore manifests = new IndexingManifestStore();
            manifests.save(IndexingCoordinator.manifestPath(root), new IndexingManifest(GENERATION, artifacts.size(),
                    Map.of(), List.of(), List.of(), "2026-11-10T00:00:00Z"));
            RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), store, manifests, root);
            ValidateRefactoringTool tool = new ValidateRefactoringTool(new McpRetrievalFacade(service));
            MaddSeamTestSupport seam = new MaddSeamTestSupport();
            seam.gateway.register(tool.descriptor(), tool::handle);
            return new Fixture(service, lucene, tool, seam);
        } catch (RuntimeException ex) {
            lucene.close();
            throw ex;
        }
    }

    record Fixture(RetrievalService service, LuceneArtifactSearch lucene, ValidateRefactoringTool tool,
                   MaddSeamTestSupport seam) implements AutoCloseable {
        ValidationResult result() { return service.validateRefactoring(SUBJECT, "delete", null, null, null, true); }
        String text() throws Exception { return seam.callText("validate_refactoring", Map.of("artifactId", SUBJECT, "changeType", "delete")); }
        @Override public void close() { service.release(); }
    }

    static int bytes(String text) { return text.getBytes(StandardCharsets.UTF_8).length; }
}
