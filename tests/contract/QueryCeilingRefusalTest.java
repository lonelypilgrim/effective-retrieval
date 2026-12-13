package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.workflow.RetrievalFailureDiagnosticService;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 392 (T008, US1, FR-001..005, FR-007, SC-001, SC-006): an over-ceiling query is REFUSED
 * with the bounded-empty page -- zero rows, the code, one hint carrying two integers, nothing
 * executed, nothing echoed -- on both modes, with or without a cursor, at a size that does not grow
 * with the query.
 *
 * <p>Calls the 8-argument {@code searchArtifactsForAgent} DIRECTLY. The parity test drives the two
 * facades; a ceiling sited in both the MCP tool and the CLI would pass parity and fail here, which is
 * why this test exists beside it rather than instead of it (pre-impl gate).
 */
class QueryCeilingRefusalTest {

    private static final int CEILING = QueryGuardBounds.CEILING;
    private static final int REAL_MAX = 208_007; // WFLY-5140@9.0.1.Final, the largest IQLoc query
    private static final String CODE = SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED;
    private static final String OVER = QueryGuardBaselineFixture.ceilingQuery(REAL_MAX);

    @TempDir
    Path projectRoot;

    private RetrievalService service() {
        return QueryGuardBaselineFixture.fixtureService(projectRoot);
    }

    private static RetrievalControls mode(String queryMode) {
        return QueryGuardBaselineFixture.controls().withQueryMode(queryMode);
    }

    /** The 8-arg overload, the one point both surfaces cross (384 FR-002; 392 FR-002). */
    private static AgentNavigationResponse<RankedResult> search(RetrievalService service, String query,
            String queryMode) {
        return service.searchArtifactsForAgent(query, null, null, mode(queryMode), null, false, false, false);
    }

    private static String json(AgentNavigationResponse<RankedResult> response) {
        return ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));
    }

    @Test
    void theRefusalPageHasTheContractShapeUnderAuto() {
        RetrievalService service = service();
        AgentNavigationResponse<RankedResult> response = search(service, OVER, "auto");

        assertThat(response.data()).isEmpty();
        assertThat(response.pageInfo().returned()).isZero();
        assertThat(response.pageInfo().hasMore()).isFalse();
        assertThat(response.pageInfo().cursor()).isNull();
        assertThat(response.continuation()).isNull();
        assertThat(response.diagnostics()).containsExactly(CODE);
        assertThat(response.refinementHints()).singleElement().satisfies(hint -> {
            assertThat(hint.reason()).isEqualTo(CODE);
            assertThat(hint.suggestedPatch()).isEqualTo(
                    Map.of("queryCeilingCodePoints", CEILING, "queryCodePoints", REAL_MAX));
            assertThat(hint.expectedEffect()).isEqualTo(new RetrievalFailureDiagnosticService()
                    .queryCeilingExceeded(CEILING, REAL_MAX).message());
        });
        assertThat(response.queryReduction()).as("nothing was reduced").isNull();
        assertThat(response.queryGrounding()).as("nothing was executed").isNull();
        assertThat(response.queryBounds()).as("a refusal is not a partial application").isNullOrEmpty();
        // 351 FR-016: the served tokenization mode is stamped on EVERY search page at this point,
        // including a refusal; it is index metadata, so it equals the value a served page carries.
        assertThat(response.tokenizationMode())
                .isEqualTo(search(service, "OrderService", "auto").tokenizationMode())
                .isNotNull();
    }

    @Test
    void theWirePayloadOmitsEveryExecutionKeyAndEchoesNothing() {
        String json = json(search(service(), OVER, "auto"));

        assertThat(json).contains("\"" + CODE + "\"");
        assertThat(json).as("integers on the wire, not strings, in the producer's insertion order -- "
                + "the hint record is never order-less, so the canonicalizer copies this order verbatim")
                .contains("\"suggestedPatch\":{\"queryCeilingCodePoints\":" + CEILING
                        + ",\"queryCodePoints\":" + REAL_MAX + "}")
                .doesNotContain("\"queryCeilingCodePoints\":\"");
        assertThat(json).doesNotContain("\"queryReduction\"").doesNotContain("\"queryGrounding\"")
                .doesNotContain("\"queryBounds\"").doesNotContain("\"cursor\":\"");
        // ResponseJson Rule 1 omits every empty list, so -- like 257's and 091b's empty pages -- the
        // refusal carries NO `data` key on the wire. Pinned, because a consumer that unwraps a page by
        // that key never sees the diagnostics (the 390 reproducer did exactly that, T028).
        assertThat(json).doesNotContain("\"data\"").contains("\"pageInfo\"");
        assertThat(json).as("no part of the query text may appear anywhere in the response (390 FR-010)")
                .doesNotContain("Zebra392Qux").doesNotContain(OVER.substring(0, 64));
    }

    @Test
    void verbatimIsNotAnEscapeHatchAndTheTwoRefusalsAreByteIdentical() {
        RetrievalService service = service();
        AgentNavigationResponse<RankedResult> auto = search(service, OVER, "auto");
        AgentNavigationResponse<RankedResult> verbatim = search(service, OVER, "verbatim");

        assertThat(verbatim.diagnostics()).containsExactly(CODE);
        assertThat(verbatim.data()).isEmpty();
        assertThat(verbatim.tokenizationMode()).isEqualTo(auto.tokenizationMode());
        assertThat(json(verbatim)).isEqualTo(json(auto));
    }

    @Test
    void aCursorDoesNotChangeTheRefusal() {
        RetrievalService service = service();
        AgentNavigationResponse<RankedResult> plain = search(service, OVER, "auto");
        AgentNavigationResponse<RankedResult> withCursor =
                service.searchArtifactsForAgent(OVER, null, null, mode("auto"), "not-a-real-cursor");

        assertThat(withCursor.continuation()).isNull();
        assertThat(withCursor.diagnostics()).containsExactly(CODE);
        assertThat(json(withCursor)).isEqualTo(json(plain));
    }

    @Test
    void theRefusalSizeDoesNotGrowWithTheQuery() {
        // SC-006 at the service layer: both lengths sit under the transport's 1 MiB frame cap; the
        // two payloads differ ONLY in the digits of the reported length.
        RetrievalService service = service();
        String small = json(search(service, QueryGuardBaselineFixture.ceilingQuery(30_000), "auto"));
        String large = json(search(service, OVER, "auto"));

        assertThat(large).as("both are refusals, or the size comparison compares two served pages "
                + "and passes on the unmodified tree -- which it did").contains("\"" + CODE + "\"");
        assertThat(small).contains("\"" + CODE + "\"");
        assertThat(large.replace(String.valueOf(REAL_MAX), "30000")).isEqualTo(small);
        assertThat(large.length()).isLessThan(4_096);
    }

    @Test
    void theHintIsAWellFormedRecordWithBoundedValues() {
        // 390 FR-003: the record's constructor enforces the per-value ceiling; a hint that can be
        // constructed is a hint that is bounded. Asserted through the type, not by re-measuring.
        RefinementHint hint = search(service(), OVER, "auto").refinementHints().getFirst();
        assertThat(hint.expectedEffect().length()).isLessThan(512);
        assertThat(hint.suggestedPatch()).hasSize(2);
    }
}
