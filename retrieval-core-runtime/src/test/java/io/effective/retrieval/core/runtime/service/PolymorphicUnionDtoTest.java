package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CG2 (Feature 274, D5/D6): {@link RetrievalService.TraverseResult} gains the additive last-position
 * per-caller carriers {@code callerConfidences: Map<String,Confidence>} + {@code callerVia: Map<String,
 * String>}. This is the PUBLIC API contract type returned to MCP/CLI (NOT a renderer-only field), so the
 * maps ARE the contract surface. Back-compat constructors keep the maps empty (byte-identity for non-union
 * traverse payloads).
 */
class PolymorphicUnionDtoTest {

    @Test
    void traverseResultCarriesAdditivePerCallerMaps() {
        Map<String, Confidence> confidences = Map.of("m:Ca", Confidence.INFERRED, "m:Ci", Confidence.HEURISTIC);
        Map<String, String> via = Map.of("m:Ca", "overrides", "m:Ci", "calls");

        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult(
                "FRESH", List.of(), false, List.of(), null, confidences, via);

        assertThat(result.callerConfidences())
                .containsEntry("m:Ca", Confidence.INFERRED)
                .containsEntry("m:Ci", Confidence.HEURISTIC);
        assertThat(result.callerVia())
                .containsEntry("m:Ca", "overrides")
                .containsEntry("m:Ci", "calls");
    }

    @Test
    void backCompatConstructorsDefaultMapsEmpty() {
        RetrievalService.TraverseResult fourArg = new RetrievalService.TraverseResult(
                "FRESH", List.of(), false, List.of());
        RetrievalService.TraverseResult fiveArg = new RetrievalService.TraverseResult(
                "FRESH", List.of(), false, List.of(), null);

        assertThat(fourArg.callerConfidences()).isEmpty();
        assertThat(fourArg.callerVia()).isEmpty();
        assertThat(fiveArg.callerConfidences()).isEmpty();
        assertThat(fiveArg.callerVia()).isEmpty();
    }
}
