package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.DegradationCauses;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import io.effective.retrieval.mcp.tools.DegradedSearchState;
import io.effective.retrieval.tests.fixtures.DegradedIndexFixtures;
import io.effective.retrieval.tests.fixtures.DegradedIndexFixtures.Kind;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Feature 533 (T011, US2, FR-007 to FR-011, SC-002): the two generation-backed search tools carry the served
 * generation's degraded state, served through the real {@code tools/call} loop over a fixture that reached its
 * state through a real run.
 */
class SearchDegradedStateTest {

    private static final Map<String, Map<String, Object>> CALLS = Map.of(
            "search_artifacts", Map.of("query", "Alpha"),
            "structural_search", Map.of("match", Map.of("kind", "java.class")));

    private static McpToolGateway gateway(RetrievalService service) {
        return McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Kind.class, names = {"EXTRACTION_INCOMPLETE", "IMPLAUSIBLE", "COVERAGE_VIOLATION",
            "CENSUS_MISSING", "DEGRADED_IMPORT"})
    void aDegradedGenerationsSearchCarriesItsStateAndExactCausesAfterGenerationId(Kind kind, @TempDir Path dir)
            throws Exception {
        RetrievalService service = DegradedIndexFixtures.prepare(kind, dir).bind();
        try {
            McpToolGateway gateway = gateway(service);
            String resolveFreshness = ServedReplyFixture.call(gateway, "resolve_symbol", Map.of("name", "Alpha"))
                    .wire().path("freshness").asText();
            assertThat(resolveFreshness).as("fixture premise: resolve_symbol reports the served state")
                    .isEqualTo(kind.served());
            for (String tool : List.of("search_artifacts", "structural_search")) {
                JsonNode wire = ServedReplyFixture.call(gateway, tool, CALLS.get(tool)).wire();
                assertThat(wire.path("freshness").asText()).as(tool + " state equals resolve_symbol's")
                        .isEqualTo(resolveFreshness);
                assertThat(strings(wire.path("degradedCauses"))).as(tool + " exact causes")
                        .containsExactlyElementsOf(kind.causes())
                        .doesNotContain("index.degraded_cause_unrecorded");
                List<String> keys = keys(wire);
                int at = keys.indexOf("generationId");
                assertThat(at).as(tool + " carries generationId").isNotNegative();
                assertThat(keys.subList(at + 1, at + 3)).as(tool + " key order")
                        .containsExactly("freshness", "degradedCauses");
            }
        } finally {
            service.release();
        }
    }

    /**
     * A {@code STALE} generation fails search's publication check at HEAD and is never served, so the served
     * clean case is the only one; the {@code STALE} statuses are covered at the decoration below.
     */
    @Test
    void aCleanGenerationsSearchCarriesNeitherKey(@TempDir Path dir) throws Exception {
        Kind kind = Kind.CLEAN;
        RetrievalService service = DegradedIndexFixtures.prepare(kind, dir).bind();
        try {
            McpToolGateway gateway = gateway(service);
            for (String tool : List.of("search_artifacts", "structural_search")) {
                JsonNode wire = ServedReplyFixture.call(gateway, tool, CALLS.get(tool)).wire();
                assertThat(wire.has("freshness")).as(tool + " " + kind).isFalse();
                assertThat(wire.has("degradedCauses")).as(tool + " " + kind).isFalse();
            }
        } finally {
            service.release();
        }
    }

    /**
     * FR-009: for a status that is not degraded the decoration hands back the very payload it was given, so the
     * served bytes are the undecorated payload's bytes (the 498 goldens pin those).
     */
    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Kind.class, names = {"CLEAN", "GRAPH_MISSING", "GRAPH_DRIFT", "INCOMPATIBLE", "NOT_INDEXED"})
    void aNonDegradedStatusLeavesThePayloadInstanceUntouched(Kind kind, @TempDir Path dir) {
        RetrievalService service = DegradedIndexFixtures.prepare(kind, dir).bind();
        try {
            RetrievalStatus status = service.status();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("generationId", "g");
            payload.put("data", List.of());
            assertThat(DegradedSearchState.decorate(payload, status)).isSameAs(payload);
        } finally {
            service.release();
        }
    }

    @Test
    void aDegradedPayloadWithoutAGenerationIdIsLeftAlone(@TempDir Path dir) {
        RetrievalService service = DegradedIndexFixtures.prepare(Kind.EXTRACTION_INCOMPLETE, dir).bind();
        try {
            RetrievalStatus status = service.status();
            assertThat(DegradationCauses.of(status)).as("premise").isNotEmpty();
            Map<String, Object> error = Map.of("error", "invalid_parameters");
            assertThat(DegradedSearchState.decorate(error, status)).isSameAs(error);
        } finally {
            service.release();
        }
    }

    @Test
    void searchSourceNeverCarriesTheKeys(@TempDir Path dir) throws Exception {
        DegradedIndexFixtures.Prepared prepared = DegradedIndexFixtures.prepare(Kind.COVERAGE_VIOLATION, dir);
        RetrievalService service = prepared.bind();
        try {
            JsonNode wire = ServedReplyFixture.call(gateway(service), "search_source",
                    Map.of("projectRoot", prepared.root().toString(), "query", "Alpha")).wire();
            assertThat(wire.path("hits").size()).as("a real answer, not a refusal: %s", wire).isPositive();
            assertThat(wire.has("freshness")).isFalse();
            assertThat(wire.has("degradedCauses")).isFalse();
        } finally {
            service.release();
        }
    }

    /** FR-011: the degraded payloads validate against the served output schemas the 518 guard reads. */
    @Test
    void theDegradedPayloadsConformToTheServedOutputSchemas(@TempDir Path dir) throws Exception {
        RetrievalService service = DegradedIndexFixtures.prepare(Kind.COVERAGE_VIOLATION, dir).bind();
        try {
            McpToolGateway gateway = gateway(service);
            for (String tool : List.of("search_artifacts", "structural_search")) {
                ServedReplyFixture.Reply reply = ServedReplyFixture.call(gateway, tool, CALLS.get(tool));
                assertThat(reply.wire().has("degradedCauses")).as("premise").isTrue();
                assertThat(SchemaValidator.validate(ServedSchemas.served().outputSchema(tool), reply.restored()))
                        .as(tool).isEmpty();
            }
        } finally {
            service.release();
        }
    }

    private static List<String> keys(JsonNode node) {
        List<String> keys = new ArrayList<>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(element -> out.add(element.asText()));
        return out;
    }
}
