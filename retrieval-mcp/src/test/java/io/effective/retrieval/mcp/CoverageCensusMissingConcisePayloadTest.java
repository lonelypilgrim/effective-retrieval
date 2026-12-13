package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (diff-gate Important 2, FR-037 / SC-017) — the CONCISE MCP payload names the
 * {@code index.census_missing} verdict, not only the {@code index.coverage_violation} one.
 *
 * <p>Concise omits {@code diagnostics[]} entirely. Before this fix the concise projection matched a
 * single code, so an FR-037 generation polled at {@code verbose=false} reported
 * {@code freshness: "INVALID"} with {@code completeness.value} and {@code censusSummary} both
 * {@code UNKNOWN} and <b>no diagnostic code at all</b> — the two INVALID kinds were distinguishable
 * only by inferring them from {@code UNKNOWN} versus {@code 0.0000}. SC-017 is written for every
 * {@code INVALID} generation, and it forbids either signal appearing only under {@code verbose=true}.
 *
 * <h2>Why the tree is HEALTHY before the census is stripped</h2>
 *
 * <p>The fixture indexes to {@code FRESH} and is demoted by exactly one variable: its persisted census
 * is removed while its census-schema marker stays. Building this on an already-{@code INVALID} tree
 * would have let an implementation that never distinguishes the two kinds pass.
 */
class CoverageCensusMissingConcisePayloadTest {

    private static final String ALPHA = "coverage-alpha";

    private static McpToolGateway healthyGateway(Path projectRoot) {
        CoverageFixtures.writeJava(projectRoot, "src/app/Alpha.java");
        RetrievalService service = RetrievalRuntimeFactory
                .withPlugins(List.of(CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src")))
                .create(projectRoot);
        return McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
    }

    @Test
    void theConcisePollNamesTheCensusMissingCodeWithoutVerbose(@TempDir Path projectRoot)
            throws Exception {
        McpToolGateway gateway = healthyGateway(projectRoot);
        JsonNode healthy = reindex(gateway, projectRoot);
        // The control, on the SAME generation the assertions below read: this tree is FRESH, so the
        // INVALID below cannot be inherited from the fixture.
        assertThat(healthy.path("freshness").textValue()).isEqualTo("FRESH");

        CoverageFixtures.dropCensusKeepingMarker(projectRoot);
        JsonNode payload = call(gateway, "{\"action\":\"inspect\"}");

        assertThat(payload.path("freshness").textValue()).isEqualTo("INVALID");
        // Proven concise: `verbose` is omitted, so diagnostics[] is not in this payload at all.
        assertThat(payload.has("diagnostics")).isFalse();
        // The stable, machine-readable code — on the surface agents poll, not only in the verbose array.
        assertThat(payload.path("coverageViolation").isObject()).isTrue();
        assertThat(payload.path("coverageViolation").path("code").textValue())
                .isEqualTo(IndexDiagnosticCodes.CENSUS_MISSING);
        // ... and the two axes stay honest: no ratio is invented for a census that is not there.
        assertThat(payload.path("completeness").path("value").textValue())
                .isEqualTo(Completeness.UNKNOWN);
        // The census summary's absent form is the literal UNKNOWN, never an omitted key: the wire
        // writer strips nulls, and an omitted key reads as "fine" (SC-009).
        assertThat(payload.path("censusSummary").textValue()).isEqualTo(Completeness.UNKNOWN);
    }

    @Test
    void theVerbosePollAgreesWithTheConciseOneOnTheCode(@TempDir Path projectRoot) throws Exception {
        // FR-026 / SC-017: concise must not be a lossier statement of a DIFFERENT fact. The verbose
        // diagnostics array is the reference the concise code is read against.
        McpToolGateway gateway = healthyGateway(projectRoot);
        reindex(gateway, projectRoot);
        CoverageFixtures.dropCensusKeepingMarker(projectRoot);

        JsonNode verbose = call(gateway, "{\"action\":\"inspect\",\"verbose\":true}");

        assertThat(verbose.path("diagnostics").toString())
                .contains(IndexDiagnosticCodes.CENSUS_MISSING);
        assertThat(verbose.path("coverageViolation").path("code").textValue())
                .isEqualTo(IndexDiagnosticCodes.CENSUS_MISSING);
    }

    @Test
    void aHealthyGenerationStillPublishesNoViolationObject(@TempDir Path projectRoot) throws Exception {
        // The control for the widening itself: matching a second code must not turn the CONDITIONAL
        // clause of FR-026 into an unconditional one.
        McpToolGateway gateway = healthyGateway(projectRoot);

        JsonNode payload = reindex(gateway, projectRoot);

        assertThat(payload.path("freshness").textValue()).isEqualTo("FRESH");
        assertThat(payload.hasNonNull("coverageViolation")).isFalse();
    }

    private static JsonNode reindex(McpToolGateway gateway, Path projectRoot) throws Exception {
        return call(gateway, """
                {"action":"reindex","projectRoot":"%s"}
                """.formatted(projectRoot.toString().replace("\\", "\\\\")));
    }

    private static JsonNode call(McpToolGateway gateway, String arguments) throws Exception {
        String json = """
                {"jsonrpc":"2.0","id":"x","method":"tools/call","params":{"name":"manage_project_index",\
                "arguments":%s}}
                """.formatted(arguments);
        return McpEntrypointFixture.toolCallContent(McpEntrypointFixture.responses(
                McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame(json)).stdout()).get(0));
    }
}
