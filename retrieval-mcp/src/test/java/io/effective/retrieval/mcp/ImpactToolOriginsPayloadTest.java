package io.effective.retrieval.mcp;

import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.A;
import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.B;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DiffSummary;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactOrigin;
import io.effective.retrieval.core.api.model.ImpactOrigins;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SeedRange;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.UnmappedRegion;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.render.ImpactRenderer;
import io.effective.retrieval.mcp.render.ResponseFormat;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 531 (T012, D4, D9): the served multi-origin payload, its refusal envelopes, schema and renderers. */
class ImpactToolOriginsPayloadTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonNode SCHEMA = ServedSchemas.served().outputSchema("impact");

    @TempDir
    Path projectRoot;

    private RetrievalService service;
    private MaddSeamTestSupport served;

    @BeforeEach
    void serve() {
        service = ImpactOriginsGraphFixture.indexed(projectRoot);
        served = new MaddSeamTestSupport();
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(service));
        served.register("impact", 65_536, in -> ImpactTool.toPayload(tool.handle(in), null));
    }

    @Test
    void aMultiOriginReplyLeadsWithTheOriginBlockAndRowsEndWithReachedFrom() throws Exception {
        JsonNode reply = call(Map.of("artifactIds", List.of(B, A)));

        assertThat(keys(reply)).startsWith("originCap", "origins").doesNotContain("originArtifactId",
                "originLocation", "diff");
        assertThat(reply.path("originCap").asInt()).isEqualTo(50);
        assertThat(reply.path("origins").get(0).path("requestedId").asText()).isEqualTo(A);
        JsonNode shared = reply.path("impacted").get(0); // the declaring class, reached from both methods
        assertThat(keys(shared)).last().isEqualTo("reachedFrom");
        assertThat(shared.path("reachedFrom")).hasSize(2);
        assertThat(SchemaValidator.validate(SCHEMA, reply)).isEmpty();
    }

    @Test
    void aSingleOriginReplyCarriesNoneOfTheNewKeys() throws Exception {
        JsonNode reply = call(Map.of("artifactId", A));

        assertThat(keys(reply)).first().isEqualTo("originArtifactId");
        assertThat(reply.toString()).doesNotContain("\"originCap\"", "\"origins\"", "\"diff\"", "\"reachedFrom\"");
    }

    @Test
    void aSummaryDetailLevelKeepsTheOriginBlockAndReachedFrom() throws Exception {
        JsonNode reply = call(Map.of("artifactIds", List.of(A, B), "detailLevel", "summary"));

        assertThat(reply.has("origins")).isTrue();
        assertThat(reply.toString()).contains("\"reachedFrom\"");
    }

    @Test
    void everyRefusalIsAMultiModeEnvelopeThatTheSchemaAccepts() throws Exception {
        List<String> fiftyOne = new ArrayList<>(IntStream.range(0, 51).mapToObj(i -> "x:o" + i).toList());
        Map<String, Map<String, Object>> refusals = new java.util.LinkedHashMap<>();
        refusals.put("impact.origin_mode_conflict", Map.of("artifactId", A, "artifactIds", List.of(B)));
        refusals.put("impact.origin_cap_exceeded", Map.of("artifactIds", fiftyOne));
        refusals.put("impact.no_origins", Map.of("artifactIds", List.of()));
        refusals.put("impact.diff_bad_ref", Map.of("seedsFromDiff", true, "baseRef", "-x"));
        refusals.put("impact.diff_bad_path", Map.of("seedsFromDiff", true, "diffPaths", List.of("../x")));

        for (Map.Entry<String, Map<String, Object>> refusal : refusals.entrySet()) {
            JsonNode reply = call(refusal.getValue());
            // The empty origins list is omitted by the serializer (absent = empty); originCap leads.
            assertThat(keys(reply)).as(refusal.getKey()).first().isEqualTo("originCap");
            assertThat(reply.has("originArtifactId")).as(refusal.getKey()).isFalse();
            assertThat(reply.path("origins")).as(refusal.getKey()).isEmpty();
            assertThat(reply.path("freshnessState").isTextual()).isTrue();
            assertThat(codes(reply)).as(refusal.getKey()).contains(refusal.getKey());
            assertThat(SchemaValidator.validate(SCHEMA, reply)).as(refusal.getKey()).isEmpty();
        }
    }

    @Test
    void noOriginModeAtAllIsAModeConflict() throws Exception {
        assertThat(codes(call(Map.of()))).containsExactly("impact.origin_mode_conflict");
        assertThat(codes(call(Map.of("baseRef", "HEAD")))).containsExactly("impact.origin_mode_conflict");
        assertThat(codes(call(Map.of("artifactId", A, "diffPaths", List.of("src")))))
                .containsExactly("impact.origin_mode_conflict");
    }

    @Test
    void aNonArrayIdListIsAnInvalidIdInTheMultiEnvelope() throws Exception {
        for (Object bad : List.of("java.method:p.T#a()", List.of(A, 7))) {
            JsonNode reply = call(Map.of("artifactIds", bad));

            assertThat(codes(reply)).containsExactly("impact.invalid_artifact_id");
            assertThat(reply.path("origins")).isEmpty();
        }
    }

    @Test
    void theRenderersShowReachedFromAndAnOriginsSection() {
        ImpactResult result = service.impact(new ImpactQuery(null, List.of(A, B), null, false,
                RetrievalControls.defaults(), null));

        String markdown = new ImpactRenderer(ResponseFormat.MARKDOWN).render(result);
        String plain = new ImpactRenderer(ResponseFormat.PLAIN).render(result);

        assertThat(markdown).startsWith("# impact — origins=2 — 5 hop(s) — freshness=CURRENT\n")
                .contains("reached from: " + A + ", " + B)
                .contains("## Origins\n\n- " + A + " — RESOLVED\n- " + B + " — RESOLVED\n");
        assertThat(plain).contains("reached from: " + A + ", " + B).contains("Origins:");
    }

    @Test
    void theRenderersShowTheDiffBlock() {
        String markdown = new ImpactRenderer(ResponseFormat.MARKDOWN).render(diffResult(1, 1));

        assertThat(markdown).contains("## Diff\n\nbase b1 → WORKTREE — 2 changed, 1 mapped, 1 unmapped, 0 untracked")
                .contains("- img.png — BINARY")
                .contains("seeded by: src/M.java HEAD:1");
    }

    @Test
    void aGatewayTrimKeepsTheOriginBlocksEvenAtTheWorstCaseShape() throws Exception {
        ImpactResult worst = diffResult(ImpactOrigins.ORIGIN_CAP, 100);
        Map<String, Object> payload = ImpactTool.toPayload(worst, null);

        Object enforced = new McpResponseTruncator().enforce(MaddSeamTestSupport.descriptor("impact", 65_536),
                payload);
        JsonNode reply = JSON.readTree(ResponseJson.toJson(enforced));

        assertThat(ResponseJson.toJson(enforced).getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                .isLessThanOrEqualTo(65_536);
        assertThat(reply.path("origins")).hasSize(ImpactOrigins.ORIGIN_CAP);
        // Every origin has the same seededByTotal, so the serializer hoists it into originsDefaults.
        JsonNode first = reply.path("origins").get(0);
        JsonNode total = first.has("seededByTotal") ? first.path("seededByTotal")
                : reply.path("originsDefaults").path("seededByTotal");
        assertThat(total.asInt()).isEqualTo(9);
        assertThat(reply.path("diff").path("unmapped")).hasSize(100);
        assertThat(codes(reply)).contains("retrieval.response_truncated");
        assertThat(reply.path("impacted").size()).isLessThan(worst.impacted().size());
    }

    private ImpactResult diffResult(int originCount, int unmappedCount) {
        List<ImpactOrigin> origins = new ArrayList<>();
        List<ImpactHop> rows = new ArrayList<>();
        for (int i = 0; i < originCount; i++) {
            String id = String.format("java.method:p.Origin%02d#m()", i);
            List<SeedRange> seeds = originCount == 1 ? List.of(new SeedRange("src/M.java", "HEAD", 1, 1))
                    : IntStream.range(0, 5).mapToObj(j -> new SeedRange(
                            String.format("src/main/java/p/Origin%02d.java", 0), "HEAD", j * 10 + 1, j * 10 + 3))
                    .toList();
            origins.add(new ImpactOrigin(id, ImpactOrigin.RESOLVED, id, new SourceLocation(
                    "src/main/java/p/Origin.java", 3, 9, RangePrecision.ARTIFACT_RANGE,
                    CoordinateSource.PRIMARY_EVIDENCE), null, seeds, originCount == 1 ? null : 9));
            for (int r = 0; r < 20; r++) {
                rows.add(new ImpactHop(String.format("java.method:q.Caller%02d_%02d#c()", i, r), "java.method",
                        "c", 1, "calls", "src/main/java/q/Caller.java:L1-L40", Confidence.EXACT, null, null, null,
                        null, List.of(id)));
            }
        }
        List<UnmappedRegion> unmapped = new ArrayList<>();
        unmapped.add(new UnmappedRegion("img.png", null, null, null, "BINARY", null));
        for (int i = 1; i < unmappedCount; i++) {
            unmapped.add(new UnmappedRegion(String.format("src/main/resources/gen/File%03d.properties", i), null,
                    null, null, "NOT_INDEXED", null));
        }
        DiffSummary diff = new DiffSummary("b1", "WORKTREE", unmappedCount + 1, 1, unmappedCount, 0, List.of(),
                originCount, unmapped, unmappedCount, Map.of("BINARY", 1, "NOT_INDEXED", unmappedCount - 1), null);
        return new ImpactResult(null, rows, GenerationFreshnessState.CURRENT, null, List.of(), null, null, null,
                null, null, new ImpactOrigins(ImpactOrigins.ORIGIN_CAP, origins, diff));
    }

    private JsonNode call(Map<String, Object> args) throws Exception {
        return JSON.readTree(served.callText("impact", new HashMap<>(args)));
    }

    private static List<String> keys(JsonNode node) {
        List<String> keys = new ArrayList<>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    private static List<String> codes(JsonNode reply) {
        List<String> codes = new ArrayList<>();
        reply.path("diagnostics").forEach(d -> codes.add(d.path("code").asText()));
        return codes;
    }
}
