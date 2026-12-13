package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T028, TQ-012 violation half) — the CONCISE MCP payload carries the violation as
 * first-class fields, not only as a count.
 *
 * <p>Concise omits {@code diagnostics[]} entirely, so a violation that lived only in that array would
 * be invisible on the payload agents actually poll: they would see {@code freshness: "INVALID"} and a
 * {@code diagnosticCount} with no way to learn what the violation was.
 *
 * <p>The job state here is deliberately NOT {@code SUCCEEDED} — this is the embedded wiring, whose
 * status has no async {@code state} at all. That makes the {@code terminal} gate in
 * {@code statusPayload} false, so {@code summaryCounts} is null: the violation fields cannot be
 * riding the terminal summary, because there is no terminal summary in this payload.
 *
 * <p>The completeness group and census summary are asserted by T028a in Phase 5 — they are turned
 * green by US3's T061, not by anything in US1, so asserting them here would leave a permanently red
 * test at the US1 checkpoint.
 */
class CoverageInvalidConcisePayloadTest {

    private static final String ALPHA = "coverage-alpha";

    /**
     * Indexes the fixture, then reads the CONCISE surface.
     *
     * <p>{@code action=reindex} renders {@code statusPayload(status)}, the 1-arg overload, which passes
     * {@code verbose=true} — so reindex is NOT the concise surface, whatever the caller asks for.
     * {@code action=inspect} with {@code verbose} omitted is. On the embedded wiring its status has no
     * async {@code state} at all, so the {@code terminal} gate is false and {@code summaryCounts} is
     * null: the concise cell below cannot be passing because the violation rode a terminal summary.
     */
    private static JsonNode concisePayload(Path projectRoot) throws Exception {
        CoverageFixtures.copyFixture("whole-index-zero", projectRoot);
        RetrievalService service = RetrievalRuntimeFactory
                .withPlugins(List.of(CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src/main/java")))
                .create(projectRoot);
        McpToolGateway gateway =
                McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
        call(gateway, """
                {"action":"reindex","projectRoot":"%s"}
                """.formatted(projectRoot.toString().replace("\\", "\\\\")));
        return call(gateway, "{\"action\":\"inspect\"}");
    }

    private static JsonNode call(McpToolGateway gateway, String arguments) throws Exception {
        String json = """
                {"jsonrpc":"2.0","id":"x","method":"tools/call","params":{"name":"manage_project_index",\
                "arguments":%s}}
                """.formatted(arguments);
        return McpEntrypointFixture.toolCallContent(McpEntrypointFixture.responses(
                McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame(json)).stdout()).get(0));
    }

    @Test
    void theConcisePayloadCarriesFreshnessAndTheViolationDetails(@TempDir Path projectRoot)
            throws Exception {
        JsonNode payload = concisePayload(projectRoot);

        assertThat(payload.path("freshness").textValue()).isEqualTo("INVALID");
        // The concise surface, proven concise: no diagnostics array, and the terminal gate is not met
        // (summaryCounts is null, which the wire writer compacts away entirely).
        assertThat(payload.has("diagnostics")).isFalse();
        assertThat(payload.hasNonNull("summaryCounts")).isFalse();

        JsonNode violation = payload.path("coverageViolation");
        assertThat(violation.isObject()).isTrue();
        // Asserted by STRING EQUALITY on each key name, because FR-026 parity means the CLI must use
        // these exact names and a shape-only assertion would let the two surfaces drift apart.
        assertThat(violation.path("code").textValue()).isEqualTo(IndexDiagnosticCodes.COVERAGE_VIOLATION);
        assertThat(violation.path(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND).textValue())
                .isEqualTo(IndexDiagnosticCodes.COVERAGE_KIND_WHOLE_INDEX_ZERO);
        assertThat(violation.path(IndexDiagnosticCodes.COVERAGE_DETAIL_GENERATION_ARTIFACT_COUNT).intValue())
                .isZero();
        assertThat(violation.path(IndexDiagnosticCodes.COVERAGE_DETAIL_NUMERATOR).intValue()).isZero();
        assertThat(violation.path(IndexDiagnosticCodes.COVERAGE_DETAIL_DENOMINATOR).intValue()).isEqualTo(3);
        assertThat(violation.path(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS).isArray()).isTrue();
        assertThat(violation.path(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS).get(0)
                .path(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID).textValue()).isEqualTo(ALPHA);
    }

    @Test
    void aHealthyGenerationCarriesNoViolationObjectAtAll(@TempDir Path projectRoot) throws Exception {
        // FR-026's CONDITIONAL clause: the violation fields exist only when a verdict does. Without this
        // control an implementation that emitted the object unconditionally would pass the cell above
        // while telling every healthy project it had failed.
        //
        // The MCP wire writer COMPACTS null-valued keys away, so the observable here is "no non-null
        // coverageViolation", not "an explicit null". FR-022's explicit-key rule applies to the
        // completeness group and census summary and is US3's (T059) to reconcile with that compaction.
        CoverageFixtures.writeJava(projectRoot, "src/app/Alpha.java");
        RetrievalService service = RetrievalRuntimeFactory
                .withPlugins(List.of(CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src")))
                .create(projectRoot);
        McpToolGateway gateway =
                McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
        call(gateway, """
                {"action":"reindex","projectRoot":"%s"}
                """.formatted(projectRoot.toString().replace("\\", "\\\\")));

        JsonNode payload = call(gateway, "{\"action\":\"inspect\"}");

        assertThat(payload.path("freshness").textValue()).isEqualTo("FRESH");
        assertThat(payload.hasNonNull("coverageViolation")).isFalse();
    }

    @Test
    void theSameInvalidCellAlsoCarriesTheCompletenessGroupAndTheCensusSummary(@TempDir Path projectRoot)
            throws Exception {
        // T028a — the completeness/census half of TQ-012, on the SAME generation and the SAME
        // non-SUCCEEDED job state as the violation half above. Kept separate from that cell because it
        // is turned green by US3's unconditional keys, not by US1's violation carriage: asserting it at
        // the US1 checkpoint would have been a permanently red test with no implementation to point at.
        JsonNode payload = concisePayload(projectRoot);

        assertThat(payload.path("freshness").textValue()).isEqualTo("INVALID");
        // Deliberately re-stated: the job state is NOT "SUCCEEDED" here, so the `terminal` gate is
        // false. An implementation that hung either key off that gate publishes nothing on this payload.
        assertThat(payload.path("state").textValue()).isEqualTo("INVALID");
        assertThat(payload.hasNonNull("summaryCounts")).isFalse();

        JsonNode completeness = payload.path("completeness");
        assertThat(completeness.isObject()).isTrue();
        assertThat(completeness.path("value").textValue()).isEqualTo("0.0000");
        assertThat(completeness.path("numerator").intValue()).isZero();
        assertThat(completeness.path("denominator").intValue()).isEqualTo(3);
        assertThat(completeness.path("basisLabel").textValue())
                .isEqualTo(io.effective.retrieval.core.api.model.Completeness.BASIS_LABEL);

        JsonNode census = payload.path("censusSummary");
        assertThat(census.isObject()).isTrue();
        assertThat(census.path("completenessDenominator").intValue()).isEqualTo(3);
        assertThat(census.path("honestZero").booleanValue()).isFalse();
    }
}
