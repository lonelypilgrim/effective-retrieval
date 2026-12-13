package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T054 = **A1**, CLI half) — the operational payload and the human render both carry the
 * completeness group and the census summary for a {@code FRESH}, partially covered generation.
 *
 * <p>The human line matters as much as the JSON here. An operator who runs {@code index} and reads
 * {@code freshness=FRESH, diagnostics=0} has been told the index is fine; the same run covered two of
 * five files. Omitting the field is not a neutral choice — an absent field reads as "fine", which is
 * exactly the inference SC-009 forbids.
 */
class CoverageFreshPartialOperationalPayloadTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String JAVA_PLUGIN = "coverage-java";

    private static RetrievalCliFacade facadeOver(Path projectRoot) {
        CoverageFixtures.copyFixture("partial-coverage", projectRoot);
        return new RetrievalCliFacade(RetrievalRuntimeFactory
                .withPlugins(List.of(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java")))
                .create(projectRoot));
    }

    @Test
    void theOperationalJsonCarriesTheCompletenessGroupOnAFreshGeneration(@TempDir Path projectRoot)
            throws Exception {
        CliTestFixture.Invocation inv = CliTestFixture.run(facadeOver(projectRoot),
                "index", projectRoot.toString(), "--format", "json");

        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.get("freshness").asText()).isEqualTo("FRESH");
        // No verdict on this generation, so the conditional violation object is absent — and the
        // completeness group is present anyway. That pair is the whole point of the cell.
        assertThat(tree.hasNonNull("coverageViolation")).isFalse();

        JsonNode completeness = tree.get("completeness");
        assertThat(completeness).isNotNull();
        assertThat(completeness.path("value").asText()).isEqualTo("0.4000");
        assertThat(completeness.path("numerator").asInt()).isEqualTo(2);
        assertThat(completeness.path("denominator").asInt()).isEqualTo(5);
        assertThat(completeness.path("basisLabel").asText()).isEqualTo(Completeness.BASIS_LABEL);
    }

    @Test
    void theOperationalJsonCarriesTheCensusSummaryToo(@TempDir Path projectRoot) throws Exception {
        CliTestFixture.Invocation inv = CliTestFixture.run(facadeOver(projectRoot),
                "index", projectRoot.toString(), "--format", "json");

        JsonNode census = MAPPER.readTree(inv.stdout().strip()).get("censusSummary");
        assertThat(census).isNotNull();
        assertThat(census.path("completenessNumerator").asInt()).isEqualTo(2);
        assertThat(census.path("completenessDenominator").asInt()).isEqualTo(5);
        assertThat(census.path("walkedFileCount").asInt()).isEqualTo(6);
        assertThat(census.path("honestZero").asBoolean()).isFalse();
    }

    @Test
    void theHumanRenderStatesTheCompletenessRatherThanOmittingIt(@TempDir Path projectRoot) {
        CliTestFixture.Invocation inv = CliTestFixture.run(facadeOver(projectRoot),
                "index", projectRoot.toString(), "--format", "plain");

        assertThat(inv.stdout()).contains("freshness=FRESH");
        assertThat(inv.stdout()).contains("completeness=0.4000");
        // The untruncated pair rides the human line too: a bare "0.4000" is a number an operator cannot
        // check, and FR-006 forbids publishing the ratio without the counts it came from.
        assertThat(inv.stdout()).contains("2/5");
    }

    @Test
    void theCliAndTheServiceAgreeOnTheExactCharactersOfTheValue(@TempDir Path projectRoot)
            throws Exception {
        RetrievalCliFacade facade = facadeOver(projectRoot);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "index", projectRoot.toString(), "--format", "json");

        String rendered = MAPPER.readTree(inv.stdout().strip())
                .get("completeness").path("value").asText();
        // The CLI renders the STORED string; it does not re-derive the ratio. A surface that formatted
        // its own double would produce "0.4" here and pass a numeric-tolerance assertion.
        assertThat(rendered).isEqualTo(facade.status().completeness().value());
    }
}
