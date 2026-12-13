package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.CensusSummary;
import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T059) — the presence matrix: which index-state fields appear, and when.
 *
 * <p>Every cell here exists because the obvious implementation drops it. The completeness group and the
 * census summary are written OUTSIDE {@code statusPayload}'s {@code if (verbose) … else …} block
 * precisely so that neither the branch nor the {@code terminal = "SUCCEEDED".equals(state)} gate can
 * delete them; putting either key inside the branch passes the verbose tests and publishes nothing on
 * the concise payload agents poll, and putting either behind {@code terminal} publishes nothing at all
 * on the embedded wiring, where {@code state} is null.
 *
 * <p>These cells call the payload builder directly rather than driving a pipeline. That is deliberate:
 * a matrix needs the aggregate and the job state as free variables, and an in-flight or legacy status
 * cannot be produced on demand by an index run. The pipeline-realistic cells for the same fields are
 * A1, A2 and A9.
 */
class IndexStatePresenceMatrixTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String JAVA_PLUGIN = "coverage-java";

    private static final Completeness PARTIAL =
            Completeness.of(2, 5, false);
    private static final CensusSummary SUMMARY = new CensusSummary(6, 2, 5, 0, 1, false, false,
            List.of(new CensusSummary.ExtensionCount(".java", 5)), null,
            List.of(new CensusSummary.ExtractorRow(JAVA_PLUGIN, 5, 2, "COMPLETED", "matched-nonzero")),
            null, List.of(), null, null);

    private static RetrievalStatus statusWith(String state, String freshness, Completeness completeness,
            CensusSummary census) {
        return new RetrievalStatus("gen-1", "gen-1", freshness, List.of(), state, "/srv/demo", "job-1",
                null, null, null, null, 0L, null, completeness, census);
    }

    private static JsonNode payload(RetrievalStatus status, boolean verbose) throws Exception {
        return MAPPER.readTree(ResponseJson.toJson(McpServerMain.statusPayload(status, verbose)));
    }

    @Test
    void bothKeysSurviveEveryCombinationOfVerboseAndTerminal() throws Exception {
        List<RetrievalStatus> cells = List.of(
                statusWith("SUCCEEDED", "FRESH", PARTIAL, SUMMARY),
                statusWith(null, "FRESH", PARTIAL, SUMMARY),
                statusWith("SUCCEEDED", "INVALID", Completeness.of(0, 3, false), SUMMARY),
                statusWith(null, "STALE", PARTIAL, SUMMARY),
                statusWith("SUCCEEDED", "FRESH", Completeness.unknown(), null));

        for (RetrievalStatus status : cells) {
            for (boolean verbose : List.of(true, false)) {
                JsonNode rendered = payload(status, verbose);
                assertThat(rendered.has("completeness"))
                        .as("completeness on %s/%s verbose=%s", status.state(), status.freshness(), verbose)
                        .isTrue();
                assertThat(rendered.has("censusSummary"))
                        .as("censusSummary on %s/%s verbose=%s", status.state(), status.freshness(), verbose)
                        .isTrue();
                assertThat(rendered.path("completeness").path("basisLabel").textValue())
                        .isEqualTo(Completeness.BASIS_LABEL);
            }
        }
    }

    @Test
    void aBoundCensuslessGenerationPublishesTheLiteralUnknownRatherThanAnOmittedKey() throws Exception {
        JsonNode rendered = payload(statusWith("SUCCEEDED", "FRESH", Completeness.unknown(), null), false);

        // The shared Rule-1 pass strips null / "" / [] / {} from every payload on BOTH wires, so
        // "censusSummary": null serializes to no key at all. Publishing the literal token is the only
        // rendering of "bound, but no census" that a reader can actually see.
        assertThat(rendered.path("censusSummary").textValue()).isEqualTo(Completeness.UNKNOWN);
        assertThat(rendered.path("completeness").path("value").textValue())
                .isEqualTo(Completeness.UNKNOWN);
    }

    @Test
    void anInvalidAggregateSurfacesAsTheWireStateOnTheSynchronousPath() throws Exception {
        // FR-038: `state` falls back to `freshness` when there is no async job state, so an INVALID
        // generation on the embedded wiring must be terminal and visible in `state` — never filtered by
        // a terminal/non-terminal gate, and never renamed.
        JsonNode rendered = payload(statusWith(null, "INVALID", Completeness.of(0, 3, false), SUMMARY),
                false);

        assertThat(rendered.path("state").textValue()).isEqualTo("INVALID");
        assertThat(rendered.path("freshness").textValue()).isEqualTo("INVALID");
    }

    @Test
    void noSurfaceEmitsAStandalonePercentageOrBareRatio() throws Exception {
        JsonNode rendered = payload(statusWith("SUCCEEDED", "FRESH", PARTIAL, SUMMARY), true);

        // FR-006 / SC-004 as a NEGATIVE assertion over the serialized keys, not an eyeball. The ratio is
        // publishable only as {value, numerator, denominator, basisLabel}, so any top-level key naming a
        // percentage or a coverage number would be a second, unqualified representation of it.
        rendered.fieldNames().forEachRemaining(name -> assertThat(name)
                .doesNotContainIgnoringCase("percent")
                .isNotEqualTo("completenessValue")
                .isNotEqualTo("completenessRatio")
                .isNotEqualTo("coverage")
                .isNotEqualTo("coverageRatio"));
        // And inside the group the value never appears without the pair that justifies it.
        JsonNode group = rendered.path("completeness");
        assertThat(group.has("numerator")).isTrue();
        assertThat(group.has("denominator")).isTrue();
        assertThat(group.path("value").textValue()).isEqualTo("0.4000");
    }

    @Test
    void theAsyncJobEnvelopeReconcilesWithTheOnDiskCoverageVerdict(@TempDir Path projectRoot)
            throws Exception {
        // FR-038 on the fourth serve-time construction: the async job envelope maps SUCCEEDED to FRESH
        // from the JOB's outcome alone. The job did succeed — it ran to completion — but the generation
        // it produced is INVALID, and an agent polling index state must be told that.
        CoverageFixtures.copyFixture("whole-index-zero", projectRoot);
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory
                .withPlugins(List.of(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java"))));

        facade.indexProject(projectRoot, false, 300);
        RetrievalStatus status = awaitTerminal(facade, projectRoot);

        assertThat(status.state()).isEqualTo("SUCCEEDED");
        assertThat(status.freshness()).isEqualTo("INVALID");
        assertThat(status.completeness()).isNotNull();
        assertThat(status.completeness().value()).isEqualTo("0.0000");
        assertThat(status.censusSummary()).isNotNull();
    }

    private static RetrievalStatus awaitTerminal(McpRetrievalFacade facade, Path projectRoot)
            throws Exception {
        RetrievalStatus latest = null;
        for (int attempt = 0; attempt < 100; attempt++) {
            latest = facade.indexStatus(projectRoot);
            if ("SUCCEEDED".equals(latest.state())) {
                return latest;
            }
            Thread.sleep(100);
        }
        return latest;
    }
}
