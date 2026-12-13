package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T054 = **A1**) — a {@code FRESH}, {@code SUCCEEDED}, 40%-complete generation publishes
 * its completeness on the CONCISE payload agents actually poll.
 *
 * <p>This is the cell TQ-012 could not cover. TQ-012's generation is {@code INVALID}, so an
 * implementation that gated the completeness group and the census summary on a coverage verdict — or on
 * the {@code terminal} / {@code SUCCEEDED} branch — passes it and still publishes nothing here. And
 * "here" is the common case: almost every real generation is fresh, successful, and incompletely
 * covered.
 *
 * <p>Production (async) wiring on purpose, so {@code state} really is {@code "SUCCEEDED"} and the
 * {@code terminal} gate really is true — the one arrangement in which a gated implementation would
 * still look correct on the violation cell.
 */
class CoverageFreshPartialConcisePayloadTest {

    private static final String JAVA_PLUGIN = "coverage-java";

    private static JsonNode concisePayloadAfterIndexing(Path projectRoot) throws Exception {
        CoverageFixtures.copyFixture("partial-coverage", projectRoot);
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(RetrievalRuntimeFactory
                .withPlugins(List.of(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java"))),
                true);
        call(gateway, """
                {"action":"reindex","projectRoot":"%s"}
                """.formatted(projectRoot.toString().replace("\\", "\\\\")));
        return awaitTerminal(gateway);
    }

    /** Polls the CONCISE surface — {@code action=inspect} with {@code verbose} omitted. */
    private static JsonNode awaitTerminal(McpToolGateway gateway) throws Exception {
        JsonNode latest = null;
        for (int attempt = 0; attempt < 100; attempt++) {
            latest = call(gateway, "{\"action\":\"inspect\"}");
            if ("SUCCEEDED".equals(latest.path("state").textValue())) {
                return latest;
            }
            Thread.sleep(100);
        }
        return latest;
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
    void aFreshSucceededPartiallyCoveredGenerationPublishesTheCompletenessGroup(@TempDir Path projectRoot)
            throws Exception {
        JsonNode payload = concisePayloadAfterIndexing(projectRoot);

        assertThat(payload.path("state").textValue()).isEqualTo("SUCCEEDED");
        assertThat(payload.path("freshness").textValue()).isEqualTo("FRESH");
        // Concise, proven concise: no diagnostics array. So the completeness group is not riding one.
        assertThat(payload.has("diagnostics")).isFalse();

        JsonNode completeness = payload.path("completeness");
        assertThat(completeness.isObject()).isTrue();
        assertThat(completeness.path("value").textValue()).isEqualTo("0.4000");
        assertThat(completeness.path("numerator").intValue()).isEqualTo(2);
        assertThat(completeness.path("denominator").intValue()).isEqualTo(5);
        assertThat(completeness.path("basisLabel").textValue()).isEqualTo(Completeness.BASIS_LABEL);
    }

    @Test
    void theSameGenerationPublishesTheBoundedCensusSummary(@TempDir Path projectRoot) throws Exception {
        JsonNode payload = concisePayloadAfterIndexing(projectRoot);

        JsonNode census = payload.path("censusSummary");
        assertThat(census.isObject()).isTrue();
        assertThat(census.path("completenessNumerator").intValue()).isEqualTo(2);
        assertThat(census.path("completenessDenominator").intValue()).isEqualTo(5);
        assertThat(census.path("honestZero").booleanValue()).isFalse();
        assertThat(census.path("partialWalk").booleanValue()).isFalse();
        // The per-extension breakdown is what "ER parsed 2 of 5 files here" is made of; a summary that
        // published only the scalars would leave an agent with a ratio and no way to act on it.
        assertThat(census.path("extensionCounts").isArray()).isTrue();
        assertThat(census.path("extensionCounts").get(0).path("extension").textValue()).isEqualTo(".java");
        assertThat(census.path("extensionCounts").get(0).path("walkedFileCount").intValue()).isEqualTo(5);
    }

    /**
     * FR-004 — the truncation metadata beside a bounded list has to describe THAT list.
     *
     * <p>Asserted against the serialized arrays rather than against literals, because the shipped defect
     * was precisely a metadata block that disagreed with the arrays next to it: a packaged-jar run
     * published 2 extension entries and 24 extractor rows under {@code originalItems: 0}. A consumer
     * reading that block cannot tell a truncated census from a complete one — it reads as "nothing was
     * there", which is the inference SC-009 forbids.
     */
    @Test
    void theCensusTruncationBlocksDescribeTheArraysTheyShipWith(@TempDir Path projectRoot)
            throws Exception {
        JsonNode census = concisePayloadAfterIndexing(projectRoot).path("censusSummary");

        int extensions = census.path("extensionCounts").size();
        int rows = census.path("extractorRows").size();
        assertThat(extensions).isPositive();
        assertThat(rows).isPositive();

        assertThat(census.path("extensionTruncation").path("originalItems").intValue())
                .isEqualTo(extensions);
        assertThat(census.path("extensionTruncation").path("returnedItems").intValue())
                .isEqualTo(extensions);
        assertThat(census.path("extensionTruncation").path("omittedItems").intValue()).isZero();
        assertThat(census.path("extractorTruncation").path("originalItems").intValue()).isEqualTo(rows);
        assertThat(census.path("extractorTruncation").path("returnedItems").intValue()).isEqualTo(rows);
        assertThat(census.path("extractorTruncation").path("omittedItems").intValue()).isZero();
        // Nothing was dropped, so there is no remainder key at all — not a zero one.
        assertThat(census.has("extensionOther")).isFalse();
        assertThat(census.has("extractorOther")).isFalse();
    }

    @Test
    void noSurfaceEmitsABarePercentageOrRatioOutsideTheGroup(@TempDir Path projectRoot) throws Exception {
        JsonNode payload = concisePayloadAfterIndexing(projectRoot);

        // FR-006 / SC-004, asserted over the serialized payload rather than by eye: the ratio has no
        // representation outside the completeness group, so a reader can never see a number without its
        // numerator, denominator and basis label.
        payload.fieldNames().forEachRemaining(name ->
                assertThat(name).doesNotContain("percent").doesNotContain("Percent")
                        .isNotEqualTo("completenessRatio").isNotEqualTo("coverage"));
        assertThat(payload.path("completeness").path("value").textValue()).isEqualTo("0.4000");
    }
}
