package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 401 — the failure messages nothing else reads.
 *
 * <p>{@code formsThatDisagree} shipped with its {@code .formatted(...)} bound to the second half of
 * a concatenated literal, so the message it produced was the literal {@code "%s: %s applies %s, %s
 * applies %s …"} with no values in it: a guard that fails while naming neither the control nor the
 * forms nor the values. It reached the final review because no assertion ever read the string —
 * which is exactly the class of defect this feature exists to remove, committed inside the feature
 * that removes it. This is the third instance of that precedence slip in this branch.
 */
class ControlLayersMessageTest {

    @Test
    @DisplayName("a form disagreement names the control, both forms and both values")
    void theDisagreementMessageInterpolatesItsArguments() {
        Map<String, RetrievalControls> captured = new LinkedHashMap<>();
        captured.put("trace_boundary_flow@entrypoint", RetrievalControls.defaults());
        captured.put("trace_boundary_flow@table",
                RetrievalControls.defaults().withGraphExpand(true));

        List<String> disagreements = ControlLayers.formsThatDisagree(captured);

        assertThat(disagreements).hasSize(1);
        assertThat(disagreements.get(0))
                .contains("graphExpand")
                .contains("trace_boundary_flow@entrypoint")
                .contains("trace_boundary_flow@table")
                .contains("false")
                .contains("true")
                .doesNotContain("%s");
    }

    @Test
    @DisplayName("forms that agree produce no disagreement, and a single form is never compared")
    void agreeingFormsAndLoneFormsProduceNothing() {
        Map<String, RetrievalControls> agreeing = new LinkedHashMap<>();
        agreeing.put("trace_boundary_flow@entrypoint", RetrievalControls.defaults());
        agreeing.put("trace_boundary_flow@table", RetrievalControls.defaults());
        agreeing.put("search_artifacts", RetrievalControls.defaults().withGraphExpand(true));

        assertThat(ControlLayers.formsThatDisagree(agreeing))
                .as("a lone form has nothing to disagree with, and must not be compared against a "
                        + "different served name")
                .isEmpty();
    }
}
