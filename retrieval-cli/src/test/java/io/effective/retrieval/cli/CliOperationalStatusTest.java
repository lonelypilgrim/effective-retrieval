package io.effective.retrieval.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 126 T017: operational-status commands under {@code --format json} each emit a single JSON
 * status object with documented stable keys and exit code {@code 0} (C5).
 *
 * <p>Commands covered: switch-project, index, loc, status, diagnostics, plugins. Also:
 * {@code loc --json} vs {@code loc --format json} consistency.
 */
class CliOperationalStatusTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    // switch-project --format json → JSON status object with ok=true
    @Test
    void switchProjectEmitsJsonStatusObjectWithExitZero() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "index", "bind", "/tmp", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.isObject()).isTrue();
        assertThat(tree.get("ok").asBoolean()).isTrue();
        assertThat(tree.get("command").asText()).isEqualTo("switch-project");
        assertThat(tree.has("freshness")).isTrue();
    }

    // index --format json → JSON status object with ok=true, freshness, command=index
    @Test
    void indexEmitsJsonStatusObjectWithExitZero() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "index", "/tmp", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.isObject()).isTrue();
        assertThat(tree.get("ok").asBoolean()).isTrue();
        assertThat(tree.get("command").asText()).isEqualTo("index");
        assertThat(tree.has("freshness")).isTrue();
    }

    /**
     * Feature 345 (T034, plan R8) pinned {@code index} at exit 0 on an {@code INVALID} aggregate. Feature 533
     * (FR-001, clarified "Fail; --degraded-ok passes") replaces that for the producing commands: a published but
     * degraded generation exits 3, and {@code --degraded-ok} restores exit 0. {@code ok} is true exactly when the
     * exit is 0. {@code status} keeps R8 (below): it reports, it does not produce.
     */
    @Test
    void indexExitsThreeOnAnInvalidAggregateUnlessDegradedOk() throws Exception {
        CliTestFixture.StubFacade facade = new CliTestFixture.StubFacade() {
            @Override
            public io.effective.retrieval.core.api.model.RetrievalStatus index(Path projectRoot,
                    boolean force) {
                return invalidStatus();
            }
        };

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "index", "/tmp", "--format", "json");
        assertThat(inv.exitCode()).isEqualTo(3);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.get("freshness").asText()).isEqualTo("INVALID");
        assertThat(tree.get("ok").asBoolean()).isFalse();

        CliTestFixture.Invocation accepted = CliTestFixture.run(facade,
                "index", "/tmp", "--format", "json", "--degraded-ok");
        assertThat(accepted.exitCode()).isZero();
        assertThat(MAPPER.readTree(accepted.stdout().strip()).get("ok").asBoolean()).isTrue();
    }

    /**
     * The {@code status} half of R8. Its body returns a bare {@code OK} and never inspects
     * {@code freshness} at all, so the mechanism differs from {@code index}'s — which is exactly why
     * both are asserted rather than one being assumed to cover the other.
     */
    @Test
    void statusExitsZeroOnAnInvalidAggregate() throws Exception {
        CliTestFixture.StubFacade facade = new CliTestFixture.StubFacade() {
            @Override
            public io.effective.retrieval.core.api.model.RetrievalStatus status() {
                return invalidStatus();
            }
        };

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "index", "status", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.get("freshness").asText()).isEqualTo("INVALID");
    }

    /** An INVALID status carrying the coverage ERROR, as the serve-time evaluator would overlay it. */
    private static io.effective.retrieval.core.api.model.RetrievalStatus invalidStatus() {
        return new io.effective.retrieval.core.api.model.RetrievalStatus("gen-artifacts-1", "gen-graph-1",
                "INVALID", java.util.List.of(new io.effective.retrieval.core.api.model.Diagnostic(
                        io.effective.retrieval.core.api.model.IndexDiagnosticCodes.COVERAGE_VIOLATION,
                        io.effective.retrieval.core.api.model.DiagnosticSeverity.ERROR,
                        "This generation published 0 artifact(s).", java.util.List.of(), null,
                        java.util.List.of(), "Re-index the project (index --force).", "gen-artifacts-1",
                        "core-runtime", java.util.Map.of(
                                io.effective.retrieval.core.api.model.IndexDiagnosticCodes
                                        .COVERAGE_DETAIL_VIOLATION_KIND,
                                io.effective.retrieval.core.api.model.IndexDiagnosticCodes
                                        .COVERAGE_KIND_WHOLE_INDEX_ZERO))));
    }

    // loc tempDir --format json → JSON status object with productionJavaLoc, executableTestLoc
    @Test
    void locEmitsJsonStatusObjectWithExitZero() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "loc", tempDir.toString(), "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.isObject()).isTrue();
        assertThat(tree.has("productionJavaLoc")).isTrue();
        assertThat(tree.has("executableTestLoc")).isTrue();
        assertThat(tree.has("ratio")).isTrue();
        assertThat(tree.has("passes")).isTrue();
    }

    // loc --json (legacy flag) → valid compact JSON (consistent with --format json)
    @Test
    void locWithLegacyJsonFlagEmitsValidJson() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "loc", tempDir.toString(), "--json");

        assertThat(inv.exitCode()).isEqualTo(0);
        // Must parse as JSON
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.isObject()).isTrue();
    }

    // loc --json and loc --format json must produce the same fields
    @Test
    void locJsonFlagAndFormatJsonProduceConsistentFields() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation legacyInv = CliTestFixture.run(facade,
                "loc", tempDir.toString(), "--json");
        CliTestFixture.Invocation formatInv = CliTestFixture.run(facade,
                "loc", tempDir.toString(), "--format", "json");

        JsonNode legacyTree = MAPPER.readTree(legacyInv.stdout().strip());
        JsonNode formatTree = MAPPER.readTree(formatInv.stdout().strip());

        // Both must have the same top-level keys
        assertThat(legacyTree.fieldNames()).toIterable()
                .as("loc --json and --format json must have same top-level keys")
                .containsExactlyInAnyOrderElementsOf(() -> formatTree.fieldNames());
    }

    // status --format json → JSON object with freshness
    @Test
    void statusEmitsJsonObjectWithExitZero() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "index", "status", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.isObject()).isTrue();
        assertThat(tree.has("freshness")).isTrue();
        assertThat(tree.get("command").asText()).isEqualTo("status");
    }

    // diagnostics --format json → JSON object with recoveryHintTypes
    @Test
    void diagnosticsEmitsJsonObjectWithExitZero() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "index", "diagnose", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.isObject()).isTrue();
        assertThat(tree.get("command").asText()).isEqualTo("diagnostics");
        assertThat(tree.has("recoveryHintTypes")).isTrue();
    }

    // plugins --format json → JSON object with subcommands
    @Test
    void pluginsEmitsJsonObjectWithExitZero() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "plugins", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.isObject()).isTrue();
        assertThat(tree.get("command").asText()).isEqualTo("plugins");
        assertThat(tree.has("subcommands")).isTrue();
    }

}
