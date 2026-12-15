package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.structural.MatchedAttribute;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.resolve.ResolveDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CallerTargetTest {
    private static final String NAME = "p.Store#save(String)";
    private static final String ID = "java.method:" + NAME;
    private static final String PATH = "src/p/Store.java";
    private static final GenerationFreshnessState CURRENT = GenerationFreshnessState.CURRENT;
    private static final List<MatchedAttribute> MATCH = List.of(
            new MatchedAttribute("qualifiedName", List.of(NAME), false));
    private static final SourceLocation SITE = location(PATH, 3, 7);
    private static final ResolvedRef TARGET = ref(ID, NAME, Confidence.EXACT, SITE, MATCH);
    private static final ObjectMapper JSON = new ObjectMapper();

    private static SourceLocation location(String path, Integer first, Integer last) {
        return new SourceLocation(path, first, last, RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
    }

    private static ResolvedRef ref(String id, String name, Confidence confidence,
                                   SourceLocation site, List<MatchedAttribute> attrs) {
        return new ResolvedRef(id, "java.method", "save", name, confidence, attrs, PATH, site, 1);
    }

    @Test
    void discoveryDocumentsTheSwitchAndTheBoundedReverseCallRecipe() throws Exception {
        try (var in = getClass().getResourceAsStream("/mcp/tools/resolve_symbol.schema.json")) {
            JsonNode schema = JSON.readTree(in);
            assertThat(schema.at("/inputSchema/properties/callerTargets/type").asText()).isEqualTo("boolean");
            JsonNode row = schema.at("/outputSchema/definitions/resolvedRow/properties");
            assertThat(row.at("/callerTargetUnavailable/type").asText()).isEqualTo("string");
            var steps = row.at("/callerTarget/properties/traverse/properties");
            assertThat(steps.at("/maxDepth/const").asInt()).isEqualTo(1);
            assertThat(steps.at("/maxPaths/const").asInt()).isEqualTo(10);
            assertThat(steps.at("/direction/const").asText()).isEqualTo("reverse");
            assertThat(steps.at("/linkTypeFilter/const/0").asText()).isEqualTo("calls");
            assertThat(steps.at("/fromArtifactId/type").asText()).isEqualTo("string");
        }
    }

    @Test
    void onlyExplicitTrueConstrainsTheKind() {
        var plain = ResolveSymbolTool.parse(Map.of("name", "save"));
        var off = ResolveSymbolTool.parse(Map.of("name", "save", "callerTargets", false));
        assertThat(plain.request().kind()).isNull();
        assertThat(off).isEqualTo(plain);
        var on = ResolveSymbolTool.parse(Map.of("name", "save", "callerTargets", true, "limit", 50));
        assertThat(on.reject()).isNull();
        assertThat(on.request().kind()).isEqualTo("java.method");
        assertThat(on.request().limit()).isEqualTo(50);
        assertThat(on.request().name()).isEqualTo("save");
        assertThat(ResolveSymbolTool.parse(Map.of("name", "save", "callerTargets", true,
                "kind", "java.method", "limit", 50))).isEqualTo(on);
    }

    @Test
    void invalidSwitchesAndKindsCannotDropTheConstraint() {
        Map<String, Object> input = new HashMap<>();
        input.put("name", "save");
        for (Object bad : new Object[]{null, "true", "false", 1, Map.of(), List.of()}) {
            input.put("callerTargets", bad);
            var parsed = ResolveSymbolTool.parse(input);
            assertThat(parsed.request()).isNull();
            assertThat(parsed.reject()).containsEntry("error", "invalid_parameters")
                    .containsEntry("code", "caller.invalid_targets");
        }
        input.put("callerTargets", true);
        for (Object bad : new Object[]{null, "", "java.field", "java.class", List.of("java.method")}) {
            input.put("kind", bad);
            var parsed = ResolveSymbolTool.parse(input);
            assertThat(parsed.request()).isNull();
            assertThat(parsed.reject()).containsEntry("code", "caller.invalid_kind");
        }
        input.put("callerTargets", false);
        input.put("kind", "java.class");
        assertThat(ResolveSymbolTool.parse(input).request().kind()).isEqualTo("java.class");
    }

    private static JsonNode serve(ResolveSymbolOutcome outcome) {
        return JSON.valueToTree(ResolveSymbolTool.toPayload(outcome, true));
    }

    private static JsonNode unique(ResolvedRef ref) {
        return serve(ResolveSymbolOutcome.unique(ref, "gen-1", CURRENT, List.of()));
    }

    private static Diagnostic diagnostic(String code) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, code, List.of(), null, List.of(),
                null, "gen-1", "test");
    }

    @Test
    void payloadOnlyExtendsTheDeclarationWhenRequested() throws Exception {
        var source = ResolveSymbolOutcome.unique(TARGET, "gen-1", CURRENT, List.of());
        var before = ResponseJson.toJson(ResolveSymbolTool.toPayload(source));
        assertThat(before).doesNotContain("callerTarget");
        assertThat(ResponseJson.toJson(ResolveSymbolTool.toPayload(source, false))).isEqualTo(before);
        var payload = serve(source);
        assertThat(payload.path("generationId").asText()).isEqualTo("gen-1");
        assertThat(payload.path("freshness").asText()).isEqualTo("CURRENT");
        var row = (com.fasterxml.jackson.databind.node.ObjectNode) payload.path("unique");
        assertThat(row.has("callerTargetUnavailable")).isFalse();
        var choice = row.remove("callerTarget");
        assertThat(choice.path("owner").asText()).isEqualTo("p.Store");
        assertThat(choice.path("signature").asText()).isEqualTo("save(String)");
        assertThat(choice.path("traverse")).isEqualTo(JSON.readTree("""
                {"fromArtifactId":"java.method:p.Store#save(String)","direction":"reverse",
                 "maxPaths":10,"maxDepth":1,"linkTypeFilter":["calls"]}
                """));
        assertThat(row).isEqualTo((JsonNode) JSON.valueToTree(ResolveSymbolTool.toPayload(source).get("unique")));
        assertThat(ResponseJson.toJson(ResolveSymbolTool.toPayload(source))).isEqualTo(before);
    }

    @Test
    void preservesOrderAndPageBoundsEvenWhenSomeCandidatesCannotBeSelected() {
        var legacy = new ResolvedRef("java.method:q.Other#save()", "java.method", "save",
                "q.Other#save()", Confidence.EXACT, List.of(), "q/Other.java", 2);
        var page = serve(ResolveSymbolOutcome.candidates(List.of(TARGET, legacy), 9,
                "gen-2", CURRENT, List.of(diagnostic(ResolveDiagnosticCodes.LIMIT_CLAMPED))));
        assertThat(page.path("truncated").asBoolean()).isTrue();
        assertThat(page.path("omittedCount").asInt()).isEqualTo(9);
        assertThat(page.at("/diagnostics/0/code").asText()).isEqualTo("resolve.limit_clamped");
        assertThat(page.at("/candidates/0/callerTarget/traverse/fromArtifactId").asText()).isEqualTo(ID);
        assertThat(page.at("/candidates/1/rank").asInt()).isEqualTo(2);
        assertThat(page.at("/candidates/1").has("callerTarget")).isFalse();
        assertThat(page.at("/candidates/1/callerTargetUnavailable").asText()).isNotBlank();
        var clipped = serve(ResolveSymbolOutcome.candidates(List.of(TARGET), 1, "gen-2", CURRENT, List.of()));
        assertThat(clipped.has("unique")).isFalse();
        assertThat(clipped.path("candidates").size()).isEqualTo(1);
        assertThat(clipped.path("omittedCount").asInt()).isOne();
    }

    @Test
    void refusesAnAdvisoryKindFallbackAnUnavailableIndexAndAnIncompleteScan() {
        for (String code : List.of(ResolveDiagnosticCodes.INVALID_KIND, ResolveDiagnosticCodes.INDEX_UNAVAILABLE,
                ResolveDiagnosticCodes.CANDIDATE_SCAN_TRUNCATED)) {
            var refusal = serve(ResolveSymbolOutcome.unique(TARGET, "gen-1", CURRENT, List.of(diagnostic(code))));
            assertThat(refusal.path("code").asText()).isEqualTo(code);
            assertThat(refusal.has("unique")).isFalse();
            assertThat(refusal.has("noExactMatch")).isFalse();
        }
        var unavailable = serve(ResolveSymbolOutcome.none("none", GenerationFreshnessState.NOT_INDEXED,
                List.of(diagnostic(ResolveDiagnosticCodes.INDEX_UNAVAILABLE))));
        assertThat(unavailable.path("code").asText()).isEqualTo("resolve.index_unavailable");
        assertThat(unavailable.has("noExactMatch")).isFalse();
    }

    @Test
    void missingOrStalePublicationsCannotAuthorizeAChoice() {
        for (var state : GenerationFreshnessState.values()) {
            if (state == CURRENT) continue;
            var result = serve(ResolveSymbolOutcome.unique(TARGET, "gen-1", state, List.of()));
            assertThat(result.path("code").asText()).isEqualTo("caller.not_current");
            assertThat(result.has("unique")).isFalse();
        }
        for (String generation : new String[]{null, "", " "}) {
            var result = serve(ResolveSymbolOutcome.unique(TARGET, generation, CURRENT, List.of()));
            assertThat(result.path("code").asText()).isEqualTo("caller.not_current");
            assertThat(result.has("unique")).isFalse();
        }
    }

    @Test
    void retainsCheckedAbsenceAndDoesNotConvertSuggestionsToChoices() {
        var miss = ResolveSymbolOutcome.none("gen-1", CURRENT, List.of(diagnostic(ResolveDiagnosticCodes.NO_MATCH)),
                List.of(new io.effective.retrieval.index.lucene.NearMissCandidate("save", 1, ID)));
        assertThat(serve(miss).path("noExactMatch").asBoolean()).isTrue();
        assertThat(serve(miss).at("/nearMisses/0/artifactId").asText()).isEqualTo(ID);
        assertThat(serve(miss).findValues("callerTarget")).isEmpty();
        assertThat(ResolveSymbolTool.toPayload(miss, true)).isEqualTo(ResolveSymbolTool.toPayload(miss));
    }

    private static void unsupported(ResolvedRef ref) {
        var row = unique(ref).path("unique");
        assertThat(row.has("callerTarget")).isFalse();
        assertThat(row.path("callerTargetUnavailable").asText()).isNotBlank();
        assertThat(row.path("artifactId").asText()).isEqualTo(ref.artifactId());
    }

    @Test
    void rejectsInconsistentOrIncompleteIdentitiesAndEvidence() {
        unsupported(ref("java.method:q.Store#save(String)", NAME, Confidence.EXACT, SITE, MATCH));
        unsupported(ref(ID, NAME, Confidence.HEURISTIC, SITE, MATCH));
        unsupported(ref(ID, NAME, Confidence.EXACT, SITE, List.of()));
        unsupported(ref(ID, NAME, Confidence.EXACT, SITE, List.of(new MatchedAttribute("name", List.of("other"), false))));
        unsupported(ref(ID, null, Confidence.EXACT, SITE, MATCH));
        unsupported(new ResolvedRef(ID, "java.constructor", "save", NAME, Confidence.EXACT, MATCH, PATH, SITE, 1));
        for (String bad : List.of("p.Store#save", "#save()", "p.Store#read()", "p.Store#save(", "p#Store#save()")) {
            unsupported(ref("java.method:" + bad, bad, Confidence.EXACT, SITE,
                    List.of(new MatchedAttribute("qualifiedName", List.of(bad), false))));
        }
    }

    @Test
    void suppressesFileOnlyAndNonRelativeLocations() {
        unsupported(ref(ID, NAME, Confidence.EXACT, null, MATCH));
        unsupported(ref(ID, NAME, Confidence.EXACT, new SourceLocation(PATH, null, null,
                RangePrecision.FILE_ONLY, CoordinateSource.PRIMARY_EVIDENCE), MATCH));
        for (String path : List.of("/abs/Store.java", "../Store.java", "p/../Store.java",
                "C:/Store.java", "p\\..\\Store.java")) {
            unsupported(ref(ID, NAME, Confidence.EXACT, location(path, 1, 3), MATCH));
        }
    }

    @Test
    void oversizedUtf8PayloadFailsWithNarrowingAdvice() {
        String huge = "店".repeat(23_000) + ".java";
        var result = unique(new ResolvedRef(ID, "java.method", "save", NAME, Confidence.EXACT,
                MATCH, huge, location(huge, 1, 4), 1));
        assertThat(result.has("unique")).isFalse();
        assertThat(result.path("code").asText()).isEqualTo("caller.response_too_large");
        assertThat(result.path("message").asText()).containsIgnoringCase("owner");
    }

    @Test
    void bothCurrentAndUnavailableModesValidateAgainstTheServedSchema() throws Exception {
        var schema = io.effective.retrieval.mcp.schema.ServedSchemas.served().outputSchema("resolve_symbol");
        for (var state : GenerationFreshnessState.values()) {
            var outcome = ResolveSymbolOutcome.unique(TARGET, "gen-1", state, List.of());
            var data = ResolveSymbolTool.toPayload(outcome, true);
            var wire = JSON.readTree(ResponseJson.toJson(data));
            if (state != CURRENT) {
                assertThat(wire.path("freshness").asText()).isEqualTo(state.name());
                assertThat(wire.at("/diagnostics/0/code").asText()).isEqualTo("caller.not_current");
                assertThat(wire.path("generationId").asText()).isEqualTo("gen-1");
            }
            assertThat(io.effective.retrieval.mcp.golden.SchemaValidator.validate(schema, wire)).isEmpty();
        }
    }
}
