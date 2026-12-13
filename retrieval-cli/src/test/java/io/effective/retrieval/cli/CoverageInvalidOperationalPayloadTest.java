package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T028, TQ-012 violation half — the CLI surface) — the operational JSON payload and the
 * human render both carry the violation, using the SAME key names the MCP payload pins.
 *
 * <p>Before this feature the CLI map was exactly {@code ok, command, freshness, artifactGenerationId,
 * graphGenerationId, diagnosticCount}. {@code diagnosticCount} is an {@code int}, so the CLI could
 * report {@code INVALID} with a count of 1 and give the operator no way at all to learn what the
 * violation was — and an operator reading the human line is exactly the audience SC-009 is written for.
 *
 * <p>Pipeline-real: a real index run of the {@code whole-index-zero} fixture through a real
 * {@link RetrievalCliFacade}, not a stub status.
 */
class CoverageInvalidOperationalPayloadTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ALPHA = "coverage-alpha";

    private static RetrievalCliFacade facadeOver(Path projectRoot) {
        CoverageFixtures.copyFixture("whole-index-zero", projectRoot);
        return new RetrievalCliFacade(RetrievalRuntimeFactory
                .withPlugins(List.of(CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src/main/java")))
                .create(projectRoot));
    }

    @Test
    void theOperationalJsonReportsInvalidAndTheViolationDetails(@TempDir Path projectRoot)
            throws Exception {
        CliTestFixture.Invocation inv = CliTestFixture.run(facadeOver(projectRoot),
                "index", projectRoot.toString(), "--format", "json");

        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.get("freshness").asText()).isEqualTo("INVALID");

        JsonNode violation = tree.get("coverageViolation");
        assertThat(violation).isNotNull();
        // Byte-for-byte the same key names as the MCP payload (FR-026), asserted by string equality on
        // each name rather than by shape.
        assertThat(violation.path("code").asText()).isEqualTo(IndexDiagnosticCodes.COVERAGE_VIOLATION);
        assertThat(violation.path(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND).asText())
                .isEqualTo(IndexDiagnosticCodes.COVERAGE_KIND_WHOLE_INDEX_ZERO);
        assertThat(violation.path(IndexDiagnosticCodes.COVERAGE_DETAIL_GENERATION_ARTIFACT_COUNT).asInt())
                .isZero();
        assertThat(violation.path(IndexDiagnosticCodes.COVERAGE_DETAIL_NUMERATOR).asInt()).isZero();
        assertThat(violation.path(IndexDiagnosticCodes.COVERAGE_DETAIL_DENOMINATOR).asInt()).isEqualTo(3);
        assertThat(violation.path(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS).isArray()).isTrue();
        assertThat(violation.path(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS).get(0)
                .path(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID).asText()).isEqualTo(ALPHA);
    }

    @Test
    void theHumanRenderNamesTheViolationAndNeverCallsTheGenerationFresh(@TempDir Path projectRoot) {
        // --format plain: the CLI's DEFAULT format is json, so an argument-less invocation would have
        // asserted the human render against a JSON document.
        CliTestFixture.Invocation inv = CliTestFixture.run(facadeOver(projectRoot),
                "index", projectRoot.toString(), "--format", "plain");

        assertThat(inv.stdout()).contains("freshness=INVALID");
        assertThat(inv.stdout()).contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
        assertThat(inv.stdout()).contains(IndexDiagnosticCodes.COVERAGE_KIND_WHOLE_INDEX_ZERO);
        assertThat(inv.stdout()).doesNotContain("freshness=FRESH");
    }

    @Test
    void aHealthyRunPublishesNoViolationObject(@TempDir Path projectRoot) throws Exception {
        // The control: an implementation that always emitted a coverageViolation object would pass both
        // cells above while telling every healthy project it had failed.
        CoverageFixtures.writeJava(projectRoot, "src/app/Alpha.java");
        RetrievalCliFacade facade = new RetrievalCliFacade(RetrievalRuntimeFactory
                .withPlugins(List.of(CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src")))
                .create(projectRoot));

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "index", projectRoot.toString(), "--format", "json");

        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.get("freshness").asText()).isEqualTo("FRESH");
        // The strict-JSON writer compacts null-valued keys away, so the observable is "no non-null
        // coverageViolation" rather than "an explicit null" — FR-026's clause here is conditional.
        assertThat(tree.hasNonNull("coverageViolation")).isFalse();
    }

    @Test
    void theSameInvalidCellAlsoCarriesTheCompletenessGroupAndTheCensusSummary(@TempDir Path projectRoot)
            throws Exception {
        // T028a — the completeness/census half of TQ-012 on the CLI surface. Same INVALID generation as
        // the violation half; the two together discharge TQ-012 and neither does alone.
        CliTestFixture.Invocation inv = CliTestFixture.run(facadeOver(projectRoot),
                "index", projectRoot.toString(), "--format", "json");

        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.get("freshness").asText()).isEqualTo("INVALID");

        JsonNode completeness = tree.get("completeness");
        assertThat(completeness).isNotNull();
        assertThat(completeness.path("value").asText()).isEqualTo("0.0000");
        assertThat(completeness.path("numerator").asInt()).isZero();
        assertThat(completeness.path("denominator").asInt()).isEqualTo(3);
        assertThat(completeness.path("basisLabel").asText())
                .isEqualTo(io.effective.retrieval.core.api.model.Completeness.BASIS_LABEL);

        JsonNode census = tree.get("censusSummary");
        assertThat(census).isNotNull();
        assertThat(census.path("completenessDenominator").asInt()).isEqualTo(3);
        assertThat(census.path("honestZero").asBoolean()).isFalse();
    }

    @Test
    void theHumanRenderOfTheSameCellStatesTheCompletenessBesideTheViolation(@TempDir Path projectRoot) {
        CliTestFixture.Invocation inv = CliTestFixture.run(facadeOver(projectRoot),
                "index", projectRoot.toString(), "--format", "plain");

        // RC-003 binds both CLI paths. An operator reading only the human line must get the same two
        // facts an agent reading the JSON gets: it is INVALID, and it covered 0 of 3.
        assertThat(inv.stdout()).contains("freshness=INVALID");
        assertThat(inv.stdout()).contains("completeness=0.0000");
        assertThat(inv.stdout()).contains("0/3");
    }
}
