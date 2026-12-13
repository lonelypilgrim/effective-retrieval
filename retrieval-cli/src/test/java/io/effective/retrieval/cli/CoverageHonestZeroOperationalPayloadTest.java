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
 * Feature 345 (T055 = **A2**, CLI half) — the operational payload and the human render both report an
 * honest zero as an honest zero.
 *
 * <p>The CLI operational map carries diagnostic COUNTS, not codes, so {@code index.honest_zero} has no
 * representation there either — the {@code honestZero} boolean on the census summary is the carrier on
 * this surface too, and the completeness group's literal {@code UNKNOWN} is what stops the payload from
 * asserting a number it has no basis for.
 */
class CoverageHonestZeroOperationalPayloadTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String JAVA_PLUGIN = "coverage-java";

    private static RetrievalCliFacade facadeOver(Path projectRoot, String fixture) {
        CoverageFixtures.copyFixture(fixture, projectRoot);
        return new RetrievalCliFacade(RetrievalRuntimeFactory
                .withPlugins(List.of(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java")))
                .create(projectRoot));
    }

    @Test
    void theOperationalJsonPublishesUnknownWithBothScalarsAndTheHonestZeroBoolean(
            @TempDir Path projectRoot) throws Exception {
        CliTestFixture.Invocation inv = CliTestFixture.run(facadeOver(projectRoot, "honest-zero"),
                "index", projectRoot.toString(), "--format", "json");

        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.get("freshness").asText()).isEqualTo("FRESH");
        assertThat(tree.get("completeness").path("value").asText()).isEqualTo(Completeness.UNKNOWN);
        assertThat(tree.get("completeness").path("numerator").asInt()).isZero();
        assertThat(tree.get("completeness").path("denominator").asInt()).isZero();
        assertThat(tree.get("censusSummary").path("honestZero").asBoolean()).isTrue();
        assertThat(tree.get("censusSummary").path("walkedFileCount").asInt()).isEqualTo(3);
    }

    @Test
    void theHumanRenderPrintsTheLiteralUnknownRatherThanDroppingTheField(@TempDir Path projectRoot) {
        CliTestFixture.Invocation inv = CliTestFixture.run(facadeOver(projectRoot, "honest-zero"),
                "index", projectRoot.toString(), "--format", "plain");

        // An omitted field reads as "fine". The literal token is the rendering of UNKNOWN, and there is
        // no other acceptable one (FR-022).
        assertThat(inv.stdout()).contains("completeness=" + Completeness.UNKNOWN);
        assertThat(inv.stdout()).doesNotContain("completeness=0.0000");
        assertThat(inv.stdout()).doesNotContain("completeness=1.0000");
    }

    @Test
    void theServedStatusStillCarriesTheInfoDiagnosticTheseSurfacesCannotRender(@TempDir Path projectRoot) {
        RetrievalCliFacade facade = facadeOver(projectRoot, "honest-zero");
        CliTestFixture.run(facade, "index", projectRoot.toString(), "--format", "json");

        // Recorded here rather than assumed: the code exists, it is simply not renderable on a payload
        // whose diagnostic representation is an int. That is the reason the boolean above has to exist.
        assertThat(facade.status().diagnostics().stream().map(d -> d.code()).toList())
                .contains(IndexDiagnosticCodes.HONEST_ZERO);
    }

    @Test
    void aGenerationWithMatchedFilesIsNotReportedAsAnHonestZero(@TempDir Path projectRoot)
            throws Exception {
        // One-variable control on the same surface: whole-index-zero has the identical artifact count
        // and a NON-zero denominator, and it must read completely differently.
        CliTestFixture.Invocation inv = CliTestFixture.run(facadeOver(projectRoot, "whole-index-zero"),
                "index", projectRoot.toString(), "--format", "json");

        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.get("freshness").asText()).isEqualTo("INVALID");
        assertThat(tree.get("censusSummary").path("honestZero").asBoolean()).isFalse();
        assertThat(tree.get("completeness").path("value").asText()).isEqualTo("0.0000");
    }
}
