package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (diff-gate Important 2, FR-037 / SC-017 — the CLI half) — the operational status payload
 * and the human line both name {@code index.census_missing}.
 *
 * <p>The CLI payload carries {@code diagnosticCount} (an {@code int}) and the SAME bounded violation
 * projection the MCP concise payload renders. Before this fix that projection matched one code, so an
 * operator running {@code er index status --format json} against an FR-037 generation saw
 * {@code freshness: "INVALID"}, {@code diagnosticCount: 1}, {@code completeness: UNKNOWN} — and no way
 * to learn which of the two {@code INVALID} kinds had fired.
 *
 * <p>Pipeline-real: a real index run through a real {@link RetrievalCliFacade}, demoted by removing the
 * persisted census from the generation it just wrote. One variable.
 */
class CoverageCensusMissingOperationalPayloadTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ALPHA = "coverage-alpha";

    private static RetrievalCliFacade healthyFacade(Path projectRoot) {
        CoverageFixtures.writeJava(projectRoot, "src/app/Alpha.java");
        return new RetrievalCliFacade(RetrievalRuntimeFactory
                .withPlugins(List.of(CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src")))
                .create(projectRoot));
    }

    @Test
    void theOperationalJsonNamesTheCensusMissingCode(@TempDir Path projectRoot) throws Exception {
        RetrievalCliFacade facade = healthyFacade(projectRoot);
        CliTestFixture.Invocation indexed = CliTestFixture.run(facade,
                "index", projectRoot.toString(), "--format", "json");
        // The control on the same generation: it indexed FRESH, so nothing below is inherited.
        assertThat(MAPPER.readTree(indexed.stdout().strip()).get("freshness").asText()).isEqualTo("FRESH");

        CoverageFixtures.dropCensusKeepingMarker(projectRoot);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "index", "status", "--format", "json");

        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(inv.exitCode()).isZero();
        assertThat(tree.get("freshness").asText()).isEqualTo("INVALID");
        // The exact key names the MCP concise payload pins (FR-026), asserted by string equality.
        assertThat(tree.path("coverageViolation").path("code").asText())
                .isEqualTo(IndexDiagnosticCodes.CENSUS_MISSING);
        assertThat(tree.path("completeness").path("value").asText()).isEqualTo(Completeness.UNKNOWN);
        // The census summary's absent form is the literal UNKNOWN, never an omitted key (SC-009).
        assertThat(tree.path("censusSummary").asText()).isEqualTo(Completeness.UNKNOWN);
    }

    @Test
    void theHumanLineNamesTheCensusMissingCodeToo(@TempDir Path projectRoot) {
        // RC-003: an operator reading only the human line gets the same fact an agent reading the JSON
        // gets. "freshness=INVALID, diagnostics=1, completeness=UNKNOWN" alone says something is wrong
        // and nothing about what.
        RetrievalCliFacade facade = healthyFacade(projectRoot);
        CliTestFixture.run(facade, "index", projectRoot.toString(), "--format", "plain");
        CoverageFixtures.dropCensusKeepingMarker(projectRoot);

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "index", "status", "--format", "plain");

        assertThat(inv.stdout()).contains("freshness=INVALID");
        assertThat(inv.stdout()).contains(IndexDiagnosticCodes.CENSUS_MISSING);
        assertThat(inv.stdout()).contains("completeness=UNKNOWN");
        assertThat(inv.stdout()).doesNotContain("freshness=FRESH");
    }

    @Test
    void aHealthyRunStillPublishesNoViolationObject(@TempDir Path projectRoot) throws Exception {
        // The control for the widening: matching a second code must not make the object unconditional.
        RetrievalCliFacade facade = healthyFacade(projectRoot);

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "index", projectRoot.toString(), "--format", "json");

        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.get("freshness").asText()).isEqualTo("FRESH");
        assertThat(tree.hasNonNull("coverageViolation")).isFalse();
    }
}
