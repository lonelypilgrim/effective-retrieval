package io.effective.retrieval.core.api.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FlowDiagnosticCodesTest {
    @Test
    void constantsUseClosedFlowNamespaceAndValidNamespacedValues() {
        assertThat(FlowDiagnosticCodes.INVALID_ENTRY_ID).isEqualTo("flow.invalid_entry_id");
        assertThat(FlowDiagnosticCodes.NOT_INDEXED).isEqualTo("flow.not_indexed");
        assertThat(FlowDiagnosticCodes.GRAPH_UNAVAILABLE).isEqualTo("flow.graph_unavailable");
        assertThat(FlowDiagnosticCodes.ENTRY_NOT_FOUND).isEqualTo("flow.entry_not_found");
        assertThat(FlowDiagnosticCodes.NO_DOWNSTREAM_FLOW).isEqualTo("flow.no_downstream_flow");
        assertThat(FlowDiagnosticCodes.CYCLE_DETECTED).isEqualTo("flow.cycle_detected");
        assertThat(FlowDiagnosticCodes.DUPLICATE_PATH_SKIPPED).isEqualTo("flow.duplicate_path_skipped");
        assertThat(FlowDiagnosticCodes.CONFIDENCE_FILTERED).isEqualTo("flow.confidence_filtered");
        assertThat(FlowDiagnosticCodes.RESPONSE_TRUNCATED).isEqualTo("flow.response_truncated");
        assertThat(FlowDiagnosticCodes.RESPONSE_ITEM_EXCEEDS_BOUND).isEqualTo("flow.response_item_exceeds_bound");
        assertThat(FlowDiagnosticCodes.INVALID_CURSOR).isEqualTo("flow.invalid_cursor");
        assertThat(FlowDiagnosticCodes.MISSING_ARTIFACT_DETAIL).isEqualTo("flow.missing_artifact_detail");
        assertThat(FlowDiagnosticCodes.MISSING_EVIDENCE).isEqualTo("flow.missing_evidence");
        assertThat(FlowDiagnosticCodes.DATA_STORES_TRUNCATED).isEqualTo("flow.data_stores_truncated");
        assertThat(FlowDiagnosticCodes.all()).contains(FlowDiagnosticCodes.DATA_STORES_TRUNCATED);

        assertThat(FlowDiagnosticCodes.all())
                .allSatisfy(code -> assertThat(NamespacedName.requireValid(code, "code")).isEqualTo(code))
                .allSatisfy(code -> assertThat(code).startsWith("flow."));
    }
}
