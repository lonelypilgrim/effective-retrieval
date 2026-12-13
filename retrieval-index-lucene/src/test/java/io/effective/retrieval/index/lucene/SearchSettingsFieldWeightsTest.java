package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 092 (T007, FR-009/FR-018): per-field BM25F weight parsing from
 * {@code pluginSettings.search.fieldWeights.{heading|body|codeRefs}}. Covers the fixed defaults, a
 * PARTIAL override (per-key fallback), and the THREE distinct malformed cases (non-Map fieldWeights,
 * non-Number element, negative value) — each → per-field default + a {@code search.malformed_settings}
 * WARN with the exact diagnostic shape and recovered value.
 */
class SearchSettingsFieldWeightsTest {

    @Test
    void absentFieldWeightsYieldsTheFixedDefaultsAndNoDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of("testDerankingFactor", 0.5)));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        SearchSettings.FieldWeights w = settings.fieldWeights();
        assertThat(w.heading()).isCloseTo(3.0, within(0.0));
        assertThat(w.body()).isCloseTo(1.0, within(0.0));
        assertThat(w.codeRefs()).isCloseTo(1.5, within(0.0));
        assertThat(w).isEqualTo(SearchSettings.FieldWeights.DEFAULT);
        assertThat(sink).isEmpty();
    }

    @Test
    void defaultSettingsCarryTheFixedDefaultWeights() {
        SearchSettings.FieldWeights w = SearchSettings.DEFAULT.fieldWeights();
        assertThat(w.heading()).isEqualTo(3.0);
        assertThat(w.body()).isEqualTo(1.0);
        assertThat(w.codeRefs()).isEqualTo(1.5);
    }

    @Test
    void allThreeWeightsOverriddenAreParsedExactly() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of(
                "fieldWeights", Map.of("heading", 5.0, "body", 2.0, "codeRefs", 4.0))));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        SearchSettings.FieldWeights w = settings.fieldWeights();
        assertThat(w.heading()).isEqualTo(5.0);
        assertThat(w.body()).isEqualTo(2.0);
        assertThat(w.codeRefs()).isEqualTo(4.0);
        assertThat(sink).isEmpty();
    }

    @Test
    void partialOverrideKeepsPerKeyDefaultsForUnsetKeys() {
        // Only heading is overridden; body/codeRefs keep their defaults (per-key fallback).
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of(
                "fieldWeights", Map.of("heading", 7.5))));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        SearchSettings.FieldWeights w = settings.fieldWeights();
        assertThat(w.heading()).isEqualTo(7.5);
        assertThat(w.body()).isEqualTo(1.0);
        assertThat(w.codeRefs()).isEqualTo(1.5);
        assertThat(sink).isEmpty();
    }

    @Test
    void integerWeightsAreAcceptedAsNumbers() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of(
                "fieldWeights", Map.of("heading", 4, "body", 1, "codeRefs", 2))));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        SearchSettings.FieldWeights w = settings.fieldWeights();
        assertThat(w.heading()).isEqualTo(4.0);
        assertThat(w.body()).isEqualTo(1.0);
        assertThat(w.codeRefs()).isEqualTo(2.0);
        assertThat(sink).isEmpty();
    }

    @Test
    void zeroWeightIsValidAndAcceptedWithoutDiagnostic() {
        // Zero is a valid non-negative weight (disables a field's contribution); only NEGATIVE is malformed.
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of(
                "fieldWeights", Map.of("heading", 0.0))));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings.fieldWeights().heading()).isEqualTo(0.0);
        assertThat(sink).isEmpty();
    }

    @Test
    void nonMapFieldWeightsEmitsOneDiagnosticAndKeepsAllDefaults() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of(
                "fieldWeights", List.of("heading", 3.0))));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings.fieldWeights()).isEqualTo(SearchSettings.FieldWeights.DEFAULT);
        assertThat(sink).hasSize(1);
        assertDiagnosticShape(sink.get(0), "pluginSettings.search.fieldWeights");
        assertThat(sink.get(0).message())
                .contains("pluginSettings.search.fieldWeights must be a Map")
                .contains("List");
    }

    @Test
    void nonNumberWeightElementEmitsOneDiagnosticAndKeepsThatFieldDefault() {
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> weights = new HashMap<>();
        weights.put("heading", "loud");
        weights.put("body", 2.0); // valid override coexists
        ProjectProfile profile = profile(Map.of("search", Map.of("fieldWeights", weights)));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        // The malformed heading falls back to its default; the valid body override still applies.
        SearchSettings.FieldWeights w = settings.fieldWeights();
        assertThat(w.heading()).isEqualTo(3.0);
        assertThat(w.body()).isEqualTo(2.0);
        assertThat(w.codeRefs()).isEqualTo(1.5);
        assertThat(sink).hasSize(1);
        assertDiagnosticShape(sink.get(0), "pluginSettings.search.fieldWeights.heading");
        assertThat(sink.get(0).message())
                .contains("pluginSettings.search.fieldWeights.heading must be a non-negative Number")
                .contains("String");
        assertThat(sink.get(0).recommendedAction()).contains("falling back to the default 3.0");
    }

    @Test
    void negativeWeightEmitsOneDiagnosticAndKeepsThatFieldDefault() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of(
                "fieldWeights", Map.of("codeRefs", -2.0))));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        SearchSettings.FieldWeights w = settings.fieldWeights();
        assertThat(w.codeRefs()).isEqualTo(1.5);
        assertThat(w.heading()).isEqualTo(3.0);
        assertThat(w.body()).isEqualTo(1.0);
        assertThat(sink).hasSize(1);
        assertDiagnosticShape(sink.get(0), "pluginSettings.search.fieldWeights.codeRefs");
        assertThat(sink.get(0).message()).contains("below 0.0").contains("-2.0");
        assertThat(sink.get(0).recommendedAction()).contains("falling back to the default 1.5");
    }

    @Test
    void nanWeightEmitsOneDiagnosticAndKeepsThatFieldDefault() {
        // FR-018: a non-finite weight (NaN) is malformed — it would poison every BM25 score it touches —
        // so it falls back to the per-field default and emits one WARN, exactly like a negative value.
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of(
                "fieldWeights", Map.of("heading", Double.NaN))));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        SearchSettings.FieldWeights w = settings.fieldWeights();
        assertThat(w.heading()).isEqualTo(3.0);
        assertThat(w.body()).isEqualTo(1.0);
        assertThat(w.codeRefs()).isEqualTo(1.5);
        assertThat(sink).hasSize(1);
        assertDiagnosticShape(sink.get(0), "pluginSettings.search.fieldWeights.heading");
        assertThat(sink.get(0).message()).contains("not finite");
        assertThat(sink.get(0).recommendedAction()).contains("falling back to the default 3.0");
    }

    @Test
    void positiveInfinityWeightEmitsOneDiagnosticAndKeepsThatFieldDefault() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of(
                "fieldWeights", Map.of("codeRefs", Double.POSITIVE_INFINITY))));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings.fieldWeights().codeRefs()).isEqualTo(1.5);
        assertThat(sink).hasSize(1);
        assertDiagnosticShape(sink.get(0), "pluginSettings.search.fieldWeights.codeRefs");
        assertThat(sink.get(0).message()).contains("not finite");
    }

    @Test
    void multipleMalformedWeightsEachEmitTheirOwnDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> weights = new HashMap<>();
        weights.put("heading", -1.0);
        weights.put("body", "nope");
        ProjectProfile profile = profile(Map.of("search", Map.of("fieldWeights", weights)));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings.fieldWeights()).isEqualTo(SearchSettings.FieldWeights.DEFAULT);
        assertThat(sink).hasSize(2);
        assertThat(sink).allSatisfy(d -> {
            assertThat(d.code()).isEqualTo("search.malformed_settings");
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        });
    }

    private static void assertDiagnosticShape(Diagnostic d, String expectedKey) {
        assertThat(d.code()).isEqualTo("search.malformed_settings");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("search");
        assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.details()).containsEntry("key", expectedKey);
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
    }

    private static ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), null);
    }
}
