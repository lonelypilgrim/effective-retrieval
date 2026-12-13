package io.effective.retrieval.core.api.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FlowExplanationResultTest {
    @Test
    void storesSummaryFreshnessContinuationAndDefensiveCopies() {
        List<FlowStep> steps = new ArrayList<>();
        steps.add(step());
        List<Diagnostic> diagnostics = new ArrayList<>();
        diagnostics.add(diagnostic());
        ContinuationMetadata continuation = new ContinuationMetadata("cursor-1", 1,
                "explain flow java.class:Controller --cursor cursor-1", List.of("raise min_score"), true,
                List.of(FlowDiagnosticCodes.RESPONSE_TRUNCATED));

        FlowExplanationResult result = new FlowExplanationResult("java.class:Controller", "generation-1",
                GenerationFreshnessState.CURRENT, "1 flow step(s)", steps, continuation, diagnostics);

        steps.clear();
        diagnostics.clear();

        assertThat(result.entryArtifactId()).isEqualTo("java.class:Controller");
        assertThat(result.generationId()).isEqualTo("generation-1");
        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.CURRENT);
        assertThat(result.summary()).isEqualTo("1 flow step(s)");
        assertThat(result.steps()).hasSize(1);
        assertThat(result.continuation()).isSameAs(continuation);
        assertThat(result.diagnostics()).hasSize(1);
        assertThat(result.responseConfidence().highest()).isEqualTo(Confidence.EXACT);
        assertThat(result.responseConfidence().lowest()).isEqualTo(Confidence.EXACT);
        assertThat(result.responseConfidence().countsByBand()).containsExactly(Map.entry("EXACT", 1));
    }

    @Test
    void defaultsFreshnessGenerationAndSummary() {
        FlowExplanationResult result = new FlowExplanationResult("java.class:Controller", null, null,
                null, null, null, null);

        assertThat(result.generationId()).isEqualTo("not-indexed");
        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.NOT_INDEXED);
        assertThat(result.summary()).isEqualTo("0 flow step(s)");
        assertThat(result.steps()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.responseConfidence().countsByBand()).isEmpty();
    }

    @Test
    void backCompatConstructorsDefaultDataStoresReachedToEmpty() {
        FlowExplanationResult sevenArg = new FlowExplanationResult("a:1", "g1",
                GenerationFreshnessState.CURRENT, "s", List.of(step()), null, List.of());
        FlowExplanationResult eightArg = new FlowExplanationResult("a:1", "g1",
                GenerationFreshnessState.CURRENT, "s", List.of(step()), null, List.of(), null);

        assertThat(sevenArg.dataStoresReached()).isEmpty();
        assertThat(eightArg.dataStoresReached()).isEmpty();
    }

    @Test
    void canonicalConstructorCopiesDataStoresReachedAndNullNormalizesToEmpty() {
        FlowDataStore ds = new FlowDataStore("db.table:T", "T", "db.table", "read");
        FlowExplanationResult result = new FlowExplanationResult("a:1", "g1",
                GenerationFreshnessState.CURRENT, "s", List.of(step()), null, List.of(), null, List.of(ds));
        assertThat(result.dataStoresReached()).containsExactly(ds);

        FlowExplanationResult nullStores = new FlowExplanationResult("a:1", "g1",
                GenerationFreshnessState.CURRENT, "s", List.of(step()), null, List.of(), null, null);
        assertThat(nullStores.dataStoresReached()).isEmpty();
    }

    @Test
    void rejectsBlankEntryArtifactId() {
        assertThatThrownBy(() -> new FlowExplanationResult(" ", "generation-1", GenerationFreshnessState.CURRENT,
                "summary", List.of(), null, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("entryArtifactId");
    }

    private FlowStep step() {
        return new FlowStep(1, 1, "java.class:Controller", "java.class:Service", "java.class",
                "Service", "com.example.Service", "role.service", "link-1", "calls",
                Confidence.EXACT, "fixture", "java-plugin", "generation-1", "Service.java:L1-L3",
                List.of(new Evidence("java-plugin", "Service.java", 1, 3, "class Service", "fixture",
                        Confidence.EXACT)));
    }

    private Diagnostic diagnostic() {
        return new Diagnostic(FlowDiagnosticCodes.NO_DOWNSTREAM_FLOW, DiagnosticSeverity.INFO,
                "No downstream flow was found.", List.of("java.class:Controller"), null, List.of(),
                "Try a different entry artifact.", "generation-1", "core-runtime");
    }
}
