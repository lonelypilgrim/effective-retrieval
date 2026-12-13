package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T057, FR-021 / FR-022 / FR-023) — {@code UNKNOWN} is a published answer, not a missing
 * field.
 *
 * <p>Three different generations have no ratio to publish: one written before this feature existed, one
 * still being written, and one with no generation at all. Each of them must say {@code UNKNOWN} in the
 * same place a real ratio would appear. Omitting the field instead is not a smaller claim — an absent
 * field reads as "fine", which is the inference SC-009 exists to forbid, and it is the failure this
 * whole feature is a response to.
 *
 * <h2>The compaction the wire imposes</h2>
 *
 * <p>Both wire writers apply the shared Rule-1 pass, which drops {@code null}, {@code ""}, {@code []}
 * and <code>{}</code> outright. So "write the key with a null value" is NOT representable on either
 * surface: it serializes to an omitted key, which is the exact rendering FR-022 forbids. The
 * reconciliation, asserted below, is that absence is published as a NON-empty value — the completeness
 * group is always an object whose {@code value} is the literal {@code UNKNOWN}, and an unbound census
 * summary is published as the literal string {@code UNKNOWN} rather than as {@code null}.
 */
class CompletenessUnknownRenderingTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String JAVA_PLUGIN = "coverage-java";

    /** Strips the two feature-345 components from the persisted manifest — a genuine legacy shape. */
    private static void makeManifestLegacy(Path projectRoot) throws Exception {
        Path manifest = IndexingCoordinator.manifestPath(projectRoot);
        ObjectNode tree = (ObjectNode) MAPPER.readTree(manifest.toFile());
        tree.remove("censusSchemaVersion");
        tree.remove("coverageCensus");
        Files.writeString(manifest, MAPPER.writeValueAsString(tree));
    }

    private static RetrievalService indexPartialCoverage(Path projectRoot) {
        CoverageFixtures.copyFixture("partial-coverage", projectRoot);
        RetrievalService service = RetrievalRuntimeFactory
                .withPlugins(List.of(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java")))
                .create(projectRoot);
        service.indexProject(projectRoot);
        return service;
    }

    private static JsonNode payload(RetrievalStatus status, boolean verbose) throws Exception {
        return MAPPER.readTree(io.effective.retrieval.core.runtime.output.ResponseJson
                .toJson(McpServerMain.statusPayload(status, verbose)));
    }

    @Test
    void aLegacyMarkerAbsentGenerationIsReadableUndemotedAndReportsUnknown(@TempDir Path projectRoot)
            throws Exception {
        indexPartialCoverage(projectRoot);
        makeManifestLegacy(projectRoot);
        RetrievalService reopened = RetrievalRuntimeFactory
                .withPlugins(List.of(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java")))
                .create(projectRoot);

        RetrievalStatus status = reopened.status();
        JsonNode concise = payload(status, false);

        // FR-021: readable, NOT demoted. Demoting here would turn every pre-feature index in existence
        // INVALID on the first poll after an upgrade.
        assertThat(status.freshness()).isNotEqualTo("INVALID");
        assertThat(concise.path("completeness").path("value").textValue())
                .isEqualTo(Completeness.UNKNOWN);
        assertThat(concise.path("completeness").path("numerator").intValue()).isZero();
        assertThat(concise.path("completeness").path("denominator").intValue()).isZero();
        // The basis label rides even an UNKNOWN group, so a reader knows which basis the absent value
        // would have used.
        assertThat(concise.path("completeness").path("basisLabel").textValue())
                .isEqualTo(Completeness.BASIS_LABEL);
    }

    @Test
    void anInFlightJobReportsUnknownAndNeverANumericZero() throws Exception {
        RetrievalStatus running = RetrievalStatus.async("RUNNING", "/srv/demo", "job-1", null, null,
                "INDEXING", Instant.parse("2026-08-16T00:00:00Z"), Instant.parse("2026-08-16T00:00:01Z"),
                null, 0, 5L, List.of(), null);

        JsonNode concise = payload(running, false);

        // FR-018 / FR-023 / SC-010: a partially written generation has not failed to cover anything yet.
        // "0%" would be a measurement of a run that has not finished measuring.
        assertThat(concise.path("state").textValue()).isEqualTo("RUNNING");
        assertThat(concise.path("completeness").path("value").textValue())
                .isEqualTo(Completeness.UNKNOWN);
        assertThat(concise.path("completeness").path("value").textValue()).isNotEqualTo("0.0000");
        assertThat(concise.path("censusSummary").textValue()).isEqualTo(Completeness.UNKNOWN);
    }

    @Test
    void anUnboundStatusStillPublishesBothKeys() throws Exception {
        RetrievalStatus notIndexed = new RetrievalStatus(null, null, "NOT_INDEXED", List.of());

        JsonNode concise = payload(notIndexed, false);
        JsonNode verbose = payload(notIndexed, true);

        // The keys survive Rule-1 compaction because their absent form is a non-empty value. That is the
        // whole reconciliation: "an explicit null key" is unrepresentable here, and an omitted key is
        // the one rendering FR-022 rules out.
        for (JsonNode rendered : List.of(concise, verbose)) {
            assertThat(rendered.has("completeness")).isTrue();
            assertThat(rendered.path("completeness").path("value").textValue())
                    .isEqualTo(Completeness.UNKNOWN);
            assertThat(rendered.has("censusSummary")).isTrue();
            assertThat(rendered.path("censusSummary").textValue()).isEqualTo(Completeness.UNKNOWN);
        }
    }

    @Test
    void aBoundGenerationIsTheControlAndPublishesARealRatioInTheSamePlace(@TempDir Path projectRoot)
            throws Exception {
        RetrievalStatus status = indexPartialCoverage(projectRoot).status();

        JsonNode concise = payload(status, false);

        // Without this control the three cells above prove only that the key is hard-coded to UNKNOWN.
        assertThat(concise.path("completeness").path("value").textValue()).isEqualTo("0.4000");
        assertThat(concise.path("censusSummary").isObject()).isTrue();
    }

    @Test
    void theHumanRenderOfAnUnknownIsTheLiteralTokenNotAnOmission(@TempDir Path projectRoot)
            throws Exception {
        indexPartialCoverage(projectRoot);
        makeManifestLegacy(projectRoot);
        RetrievalService reopened = RetrievalRuntimeFactory
                .withPlugins(List.of(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java")))
                .create(projectRoot);

        // Asserted on the MCP verbose payload as well as concise, because the two branches are written
        // separately and only the keys OUTSIDE the branch are shared.
        JsonNode verbose = payload(reopened.status(), true);
        assertThat(verbose.path("completeness").path("value").textValue())
                .isEqualTo(Completeness.UNKNOWN);
        assertThat(verbose.path("censusSummary").textValue()).isEqualTo(Completeness.UNKNOWN);
    }
}
