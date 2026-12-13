package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (final review) — <b>both</b> routes by which an MCP client binds a project must accept a
 * generation the coverage verdict demoted to {@code INVALID}.
 *
 * <p><b>Round 2 correction.</b> The round-1 version of this javadoc called
 * {@code manage_project_index action=bind} "the ONLY route by which an MCP client binds a project", and
 * scoped itself by that claim. It is false, and the false claim is what let the Critical survive a whole
 * review round: there is a second route, {@code McpRetrievalFacade.ensureAutoBound()} — first-read
 * auto-bind off {@code EFFECTIVE_RETRIEVAL_ROOT} — and it is the route production uses, because at the
 * DEFAULT (Core) tool tier {@code manage_project_index} and {@code switch_project} are not registered at
 * all. Round 1 widened the explicit gate and left auto-bind on {@code "FRESH".equals(...)}, so on the
 * shipped jar an {@code INVALID} generation was permanently unreachable over default-tier MCP while this
 * file was green. The auto-bind cells below are the discharge; the explicit-bind cells are kept.
 *
 * <p>Measured on the shipped jar before this fix: {@code index} said {@code INVALID},
 * {@code action=inspect} said {@code INVALID}, and {@code action=bind} said
 * {@code state:"NOT_INDEXED"} with {@code index.switch_failed} and <i>"No FRESH on-disk index exists at
 * &lt;root&gt;; the active project binding is unchanged. Index this project before switching to it."</i>
 * With nothing bound, {@code get_test_coverage} returned {@code test_coverage.not_indexed},
 * {@code traverse} returned {@code index.not_indexed}, and {@code impact} said "The project has not been
 * indexed yet." — about a project that had just been indexed. SC-001 ("an aggregate of exactly INVALID
 * on every surface") and SC-008 (MCP/CLI agreement) were both falsified on production wiring while the
 * whole suite was green.
 *
 * <p>Every cell runs through {@code withRuntimeFactory}: the embedded single-service constructor has no
 * per-root binding machinery, so {@code switchProject} returns {@code switchFailed} and
 * {@code ensureAutoBound} returns at its {@code runtimeFactory == null} fast path — both before the gate.
 * A test built on it observes nothing, and EVERY other MCP-side {@code INVALID} test in this reactor is
 * built on it. That is why the round-2 Critical was invisible to a green suite.
 */
class InvalidGenerationIsBindableMcpTest {

    private static final String ALPHA = "coverage-alpha";

    /** The core-owned code with no constant of its own; the exact string the regression published. */
    private static final String NOT_INDEXED = "index.not_indexed";

    private static McpRetrievalFacade wiredFacade() {
        return McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.withPlugins(
                List.of(CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src/main/java"))));
    }

    /** Indexes out-of-band (CLI-style), exactly as {@code McpAutoBindTest} does, and returns the id. */
    private static String indexToDiskAsInvalid(Path root) {
        CoverageFixtures.copyFixture("whole-index-zero", root);
        RetrievalStatus indexed = RetrievalRuntimeFactory
                .withPlugins(List.of(CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src/main/java")))
                .create(root.toAbsolutePath().normalize())
                .indexProject(root.toAbsolutePath().normalize());
        assertThat(indexed.freshness())
                .as("precondition: this tree indexes to INVALID (the demotion under test)")
                .isEqualTo("INVALID");
        return indexed.artifactGenerationId();
    }

    @Test
    void switchProjectBindsAnInvalidGenerationAndReportsItsAggregate(@TempDir Path projectRoot) {
        String generation = indexToDiskAsInvalid(projectRoot);
        McpRetrievalFacade facade = wiredFacade();

        RetrievalStatus bound = facade.switchProject(projectRoot);

        assertThat(bound.freshness()).isEqualTo("INVALID");
        assertThat(bound.artifactGenerationId()).isEqualTo(generation);
        assertThat(bound.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(IndexDiagnosticCodes.SWITCH_FAILED);
        // Bound for real: the facade's active root moved, so every subsequent read serves this project
        // instead of answering "no active MCP project is bound".
        assertThat(facade.activeProjectRootForTest())
                .isEqualTo(projectRoot.toAbsolutePath().normalize());
        assertThat(facade.indexStatus().freshness()).isEqualTo("INVALID");
    }

    @Test
    void theWireLevelBindActionReportsInvalidRatherThanNotIndexed(@TempDir Path projectRoot)
            throws Exception {
        // The tool dispatch, not just the facade method: `action=bind` is what an MCP client calls, and
        // it is the payload the regression was measured on.
        indexToDiskAsInvalid(projectRoot);
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, wiredFacade(), null);

        JsonNode payload = call(gateway, """
                {"action":"bind","projectRoot":"%s"}
                """.formatted(projectRoot.toString().replace("\\", "\\\\")));

        assertThat(payload.path("freshness").textValue()).isEqualTo("INVALID");
        assertThat(payload.path("state").textValue()).isNotEqualTo("NOT_INDEXED");
        // The violation rides the bind payload too — the bind is not a place the verdict gets dropped.
        assertThat(payload.path("coverageViolation").isObject()).isTrue();
    }

    @Test
    void bindStillRefusesARootWithNoIndexAtAll(@TempDir Path empty) throws Exception {
        // The control. "Bind anything" would pass both cells above while binding unreadable roots.
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, wiredFacade(), null);

        JsonNode payload = call(gateway, """
                {"action":"bind","projectRoot":"%s"}
                """.formatted(empty.toString().replace("\\", "\\\\")));

        assertThat(payload.path("freshness").textValue()).isEqualTo("NOT_INDEXED");
        assertThat(payload.toString()).contains(IndexDiagnosticCodes.SWITCH_FAILED);
    }

    // ===== round 2: the AUTO-BIND route (the production one at the default tool tier) =====

    /**
     * The round-2 Critical, as a test. A fresh facade on the production {@code withRuntimeFactory}
     * wiring, {@code EFFECTIVE_RETRIEVAL_ROOT} pointed at an {@code INVALID} tree, and <b>no</b>
     * {@code switch_project} / {@code action=bind} call anywhere — which is all an agent at the default
     * tool tier can do, because neither bind tool is registered there. Before the fix this facade stayed
     * unbound and {@code indexStatus()} answered {@code NOT_INDEXED} with a null project root.
     */
    @Test
    void firstReadAutoBindBindsAnInvalidGenerationWithoutAnyExplicitBindCall(@TempDir Path projectRoot) {
        String generation = indexToDiskAsInvalid(projectRoot);
        McpRetrievalFacade facade = wiredFacade();
        facade.setAutoBindEnvForTest(projectRoot::toString);

        // The FIRST call is a read. Nothing binds this facade except ensureAutoBound.
        RetrievalStatus status = facade.indexStatus();

        assertThat(facade.activeProjectRootForTest())
                .as("auto-bind must bind an INVALID generation; leaving it unbound is what made every "
                        + "default-tier read report not-indexed about an indexed project")
                .isEqualTo(projectRoot.toAbsolutePath().normalize());
        assertThat(status.freshness()).isEqualTo("INVALID");
        assertThat(status.artifactGenerationId()).isEqualTo(generation);
        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION)
                .doesNotContain(NOT_INDEXED);
    }

    /**
     * The read surface, not just the binding flag. {@code traverse} is a Core-tier tool and was the
     * loudest of the false statements: {@code index.not_indexed} on a project that had just been indexed.
     * Post-fix it must carry the generation's real freshness and the coverage diagnostic instead.
     */
    @Test
    void aCoreTierReadToolOnAnAutoBoundInvalidGenerationDoesNotClaimNotIndexed(@TempDir Path projectRoot) {
        indexToDiskAsInvalid(projectRoot);
        McpRetrievalFacade facade = wiredFacade();
        facade.setAutoBindEnvForTest(projectRoot::toString);

        RetrievalService.TraverseResult traversed = facade.traverse(new RetrievalService.TraverseQuery(
                "java.class:app.domain.AccountBook", null, 1, 5, Set.of(),
                RetrievalService.TraverseDirection.FORWARD, false));

        assertThat(traversed.diagnostics())
                .as("index.not_indexed here is an affirmatively FALSE statement about a readable, "
                        + "indexed generation, and it strips the coverage violation FR-033 carries")
                .doesNotContain(NOT_INDEXED);
        assertThat(traversed.freshness()).isEqualTo("INVALID");
        assertThat(traversed.diagnostics()).contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    /**
     * The control for both cells above. "Auto-bind anything" would pass them while binding roots with no
     * readable index at all — and auto-bind's failure arm is silent by design, so nothing else would say.
     */
    @Test
    void autoBindStillRefusesARootWithNoIndexAtAll(@TempDir Path empty) {
        McpRetrievalFacade facade = wiredFacade();
        facade.setAutoBindEnvForTest(empty::toString);

        RetrievalStatus status = facade.indexStatus();

        assertThat(facade.activeProjectRootForTest()).isNull();
        assertThat(status.freshness()).isEqualTo("NOT_INDEXED");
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
