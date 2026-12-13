package io.effective.retrieval.core.runtime.structure;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.structure.CompletenessState;
import io.effective.retrieval.core.api.model.structure.CompletenessView;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 339 — the single wire renderer shared by all six surfaces.
 *
 * <p>These cells exist because a divergence between two renderings of this block is not hypothetical: the
 * first implementation put a typed {@code CompletenessView} on {@code RelatedContextResponse}, Jackson
 * serialized it directly, and that surface emitted {@code "state":"EMPTY"} with an empty {@code bounds}
 * array and an explicit {@code "posture":null} — a shape no other surface produced. Routing every surface
 * through this one renderer is the fix; these cells are what keep it that way.
 */
class CompletenessPayloadTest {

    @Test
    void aNullViewRendersAsNullSoCallersOmitTheKey() {
        assertThat(CompletenessPayload.of(null))
                .as("silence must be the absence of a key, and the only way six independent call sites "
                        + "can all get that right is if the renderer hands them null to test against")
                .isNull();
    }

    @Test
    void theStateIsTheWireTokenNeverTheEnumName() {
        assertThat(CompletenessPayload.of(view(CompletenessState.BUDGET_PARTIAL)))
                .containsEntry("state", "budget-partial");
        assertThat(CompletenessPayload.of(view(CompletenessState.EMPTY)))
                .containsEntry("state", "empty");
        assertThat(CompletenessPayload.of(view(CompletenessState.TRUNCATED)))
                .containsEntry("state", "truncated");
    }

    @Test
    void emptyBoundsAndNullPostureAreOmittedRatherThanEmitted() {
        Map<String, Object> payload = CompletenessPayload.of(
                new CompletenessView(CompletenessState.EMPTY, List.of(), null));

        assertThat(payload)
                .as("an empty bounds array says 'a bound fired, namely none of them', and posture:null "
                        + "says 'I have a posture and it is nothing'. Both are statements; omission is not")
                .containsOnlyKeys("state");
    }

    @Test
    void aBoundRendersAllThreeFieldsIncludingAFalseRelaxable() {
        Map<String, Object> payload = CompletenessPayload.of(new CompletenessView(
                CompletenessState.BUDGET_PARTIAL,
                List.of(new CompletenessView.BoundRef("traceNodeBudget", null, false)), "open"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bounds = (List<Map<String, Object>>) payload.get("bounds");
        assertThat(bounds).hasSize(1);
        assertThat(bounds.get(0))
                .as("relaxable:false must survive to the wire — ResponseJson preserves booleans and 0, so "
                        + "there is no excuse for the agent not being told the knob does not exist")
                .containsEntry("name", "traceNodeBudget")
                .containsEntry("relaxable", false);
    }

    @Test
    void theBlockSurvivesResponseJsonCompactionInsteadOfBeingStrippedAsEmpty() throws Exception {
        Map<String, Object> outer = new java.util.LinkedHashMap<>();
        outer.put("completeness", CompletenessPayload.of(
                new CompletenessView(CompletenessState.EMPTY, List.of(), null)));
        outer.put("rows", List.of());

        String json = ResponseJson.toJson(outer);

        assertThat(json)
                .as("stripEmpties removes empty maps from map entries. A block that ever rendered as {} "
                        + "would vanish and be indistinguishable from silence — after having been "
                        + "deliberately emitted. The mandatory state field is what makes that impossible")
                .contains("\"completeness\"")
                .contains("\"empty\"");
    }

    @Test
    void keyOrderIsStableAcrossRenderings() {
        List<String> first = new ArrayList<>(CompletenessPayload.of(new CompletenessView(
                CompletenessState.TRUNCATED,
                List.of(new CompletenessView.BoundRef("maxResults", 20, true)), "open")).keySet());
        List<String> second = new ArrayList<>(CompletenessPayload.of(new CompletenessView(
                CompletenessState.TRUNCATED,
                List.of(new CompletenessView.BoundRef("maxResults", 20, true)), "closed")).keySet());

        assertThat(first)
                .as("byte determinism across surfaces depends on this order being a property of the "
                        + "renderer rather than of whichever caller happened to build the map")
                .containsExactly("state", "bounds", "posture")
                .isEqualTo(second);
    }

    @Test
    void theStateVocabularyIsFrozenAtThreeMembers() {
        assertThat(java.util.Arrays.stream(CompletenessState.values())
                .map(CompletenessState::token).toList())
                .as("the six output schemas each hard-code this enum as a JSON Schema 'enum'. Adding a "
                        + "fourth state without updating all six would publish a value no client is "
                        + "prepared to parse, and a generated client would reject the response outright. "
                        + "If this cell fails, the schemas move in the same change or the state does not "
                        + "ship")
                .containsExactly("empty", "truncated", "budget-partial");
    }

    @Test
    void everyTokenIsKebabAndDistinctFromTheEnumName() {
        for (CompletenessState state : CompletenessState.values()) {
            assertThat(state.token())
                    .as("%s: the wire is lower-case kebab; emitting name() was the exact defect that "
                            + "shipped \"EMPTY\" from one surface while five others said \"empty\"", state)
                    .isEqualTo(state.token().toLowerCase(java.util.Locale.ROOT))
                    .doesNotContain("_");
        }
    }

    private static CompletenessView view(CompletenessState state) {
        return new CompletenessView(state, List.of(), "open");
    }
}
