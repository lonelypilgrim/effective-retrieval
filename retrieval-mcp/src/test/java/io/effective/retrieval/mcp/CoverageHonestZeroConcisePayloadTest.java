package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T055 = **A2**) — an honest zero says so, on a wire that cannot carry the diagnostic that
 * says it.
 *
 * <p>MCP strips INFO diagnostics from every payload unconditionally, so {@code index.honest_zero} is
 * invisible there by construction. That is precisely why the census summary carries a
 * {@code honestZero} boolean and why the summary is NOT gated on a coverage verdict: an honest zero has
 * no verdict, so a verdict-gated summary would delete the only honest-zero carrier this wire has and
 * leave the agent with "0 artifacts" and no explanation — the confident empty, again.
 *
 * <p>The INFO code is asserted where it does exist: on the served {@code RetrievalStatus}. It is NOT
 * asserted on the persisted manifest, because under the single-producer rule none of the four coverage
 * codes is ever written into {@code IndexingManifest.diagnostics()} — a test looking for it there would
 * fail against a correct implementation.
 */
class CoverageHonestZeroConcisePayloadTest {

    private static final String JAVA_PLUGIN = "coverage-java";

    private static RetrievalService serviceOver(Path projectRoot) {
        CoverageFixtures.copyFixture("honest-zero", projectRoot);
        return RetrievalRuntimeFactory
                .withPlugins(List.of(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java")))
                .create(projectRoot);
    }

    private static JsonNode concisePayload(Path projectRoot, RetrievalService service) throws Exception {
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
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
    void theConcisePayloadSaysTheZeroIsHonestAndReportsCompletenessUnknown(@TempDir Path projectRoot)
            throws Exception {
        JsonNode payload = concisePayload(projectRoot, serviceOver(projectRoot));

        // Not demoted: zero artifacts with a zero denominator is a valid, empty index.
        assertThat(payload.path("freshness").textValue()).isEqualTo("FRESH");
        assertThat(payload.hasNonNull("coverageViolation")).isFalse();

        JsonNode completeness = payload.path("completeness");
        assertThat(completeness.isObject()).isTrue();
        // UNKNOWN with the pair still published as 0 and 0. Reporting 0% or 100% here would each be a
        // false statement about a project no active extractor claims a single file of.
        assertThat(completeness.path("value").textValue()).isEqualTo(Completeness.UNKNOWN);
        assertThat(completeness.path("numerator").intValue()).isZero();
        assertThat(completeness.path("denominator").intValue()).isZero();
        assertThat(completeness.path("basisLabel").textValue()).isEqualTo(Completeness.BASIS_LABEL);

        assertThat(payload.path("censusSummary").path("honestZero").booleanValue()).isTrue();
        assertThat(payload.path("censusSummary").path("walkedFileCount").intValue()).isEqualTo(3);
    }

    @Test
    void theInfoCodeIsOnTheServedStatusEvenThoughTheWireCannotCarryIt(@TempDir Path projectRoot) {
        RetrievalService service = serviceOver(projectRoot);
        service.indexProject(projectRoot);

        RetrievalStatus status = service.status();

        assertThat(status.diagnostics().stream().map(d -> d.code()).toList())
                .contains(IndexDiagnosticCodes.HONEST_ZERO);
        assertThat(status.censusSummary().honestZero()).isTrue();
    }

    @Test
    void aNonHonestZeroKeepsTheBooleanOffOnTheSameWire(@TempDir Path projectRoot) throws Exception {
        // One-variable control: the SAME payload shape over a generation whose extractor domain DID
        // match files. Without it, "honestZero is true" proves only that the key exists.
        CoverageFixtures.copyFixture("whole-index-zero", projectRoot);
        RetrievalService service = RetrievalRuntimeFactory
                .withPlugins(List.of(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java")))
                .create(projectRoot);
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
        call(gateway, """
                {"action":"reindex","projectRoot":"%s"}
                """.formatted(projectRoot.toString().replace("\\", "\\\\")));

        JsonNode payload = call(gateway, "{\"action\":\"inspect\"}");

        assertThat(payload.path("freshness").textValue()).isEqualTo("INVALID");
        assertThat(payload.path("censusSummary").path("honestZero").booleanValue()).isFalse();
        assertThat(payload.path("completeness").path("value").textValue()).isEqualTo("0.0000");
    }
}
