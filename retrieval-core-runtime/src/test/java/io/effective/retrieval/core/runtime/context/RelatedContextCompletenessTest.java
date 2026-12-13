package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.structure.CompletenessState;
import io.effective.retrieval.core.api.model.structure.CompletenessView;
import io.effective.retrieval.core.runtime.structure.CompletenessPayload;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 339 (FR-008a) — the silence path on {@code assemble_related_context}, asserted against the
 * SERIALIZED JSON rather than against the record.
 *
 * <p>This surface is the one where a nullable component is not enough on its own. Both the MCP tool and
 * the CLI hand the record straight to Jackson, and {@code ResponseJson}'s three compaction passes are
 * {@code Map}/{@code List} walks with a bare fall-through — they never reach a record's components. So a
 * plain nullable component would serialize as {@code "completeness": null}: a key that says nothing, on
 * the one surface where the key's ABSENCE is the signal. Only {@code @JsonInclude(NON_NULL)} removes it,
 * and only a serialized assertion can prove it was removed.
 */
class RelatedContextCompletenessTest {

    @Test
    void theSilencePathOmitsTheKeyEntirelyFromTheSerializedJson() throws Exception {
        String json = ResponseJson.toJson(response(null));

        assertThat(json)
                .as("not \"completeness\":null and not \"completeness\":{} — the key must be gone. A "
                        + "record component is invisible to stripEmpties, so this is the only place the "
                        + "difference shows up")
                .doesNotContain("completeness");
    }

    @Test
    void theRecordPathEmitsTheSAMEShapeAsEveryOtherSurface() throws Exception {
        String json = ResponseJson.toJson(response(CompletenessPayload.of(
                new CompletenessView(CompletenessState.EMPTY, List.of(), "open"))));

        assertThat(json)
                .as("the wire token, not the enum NAME. A typed component here was serialized by Jackson "
                        + "directly and produced \"state\":\"EMPTY\" plus an empty bounds array and an "
                        + "explicit posture:null — a shape no other surface emits. Holding the rendered "
                        + "map makes the six byte-identical by construction")
                .contains("\"state\":\"empty\"")
                .doesNotContain("\"EMPTY\"")
                .doesNotContain("\"bounds\":[]")
                .doesNotContain("\"posture\":null");
    }

    @Test
    void anEmittedBlockSurvivesSerializationIntact() throws Exception {
        String json = ResponseJson.toJson(response(CompletenessPayload.of(new CompletenessView(CompletenessState.EMPTY,
                List.of(), "open"))));

        assertThat(json).contains("\"completeness\"").contains("\"empty\"").contains("\"open\"");
    }

    @Test
    void theBlockPrecedesTheRowListInSerializedKeyOrder() throws Exception {
        // Feature 498: an empty rankedResources is omitted, so the ordering is asserted on a packet that has
        // a summary and one resource — both neighbours present.
        RelatedContextResponse base = response(CompletenessPayload.of(new CompletenessView(CompletenessState.EMPTY,
                List.of(), "open")));
        RelatedContextResponse withNeighbours = new RelatedContextResponse(base.prompt(), base.interpretedIntent(),
                base.intentConfidence(), base.intentEvidence(), base.generationId(), base.snapshotId(),
                base.freshness(), Summary.ofDeterministic("s"), base.completeness(),
                List.of(new RankedResource(1, "a:b", "java.method", "b", "a.b", "m", "p", 1, "primary", null,
                        List.of("why"), null, List.of(), List.of(), null)),
                List.of(), List.of(), List.of(), List.of(), base.omitted(), List.of());
        String json = ResponseJson.toJson(withNeighbours);

        assertThat(json.indexOf("\"completeness\""))
                .as("after summary").isGreaterThan(json.indexOf("\"summary\""));
        assertThat(json.indexOf("\"completeness\""))
                .as("FR-005: record component order drives wire order here — there are no Jackson "
                        + "ordering annotations in this package — so the component sits between summary "
                        + "and rankedResources")
                .isLessThan(json.indexOf("\"rankedResources\""))
                .isGreaterThan(-1);
    }

    private static RelatedContextResponse response(java.util.Map<String, Object> completeness) {
        return new RelatedContextResponse("p", "understand", "EXACT", List.of(), "g", "s", "FRESH",
                null, completeness, List.of(), List.of(), List.of(), List.of(), List.of(),
                OmittedAccount.none(), List.of());
    }
}
