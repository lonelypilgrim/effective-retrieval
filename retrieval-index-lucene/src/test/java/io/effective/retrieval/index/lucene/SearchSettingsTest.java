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

class SearchSettingsTest {

    @Test
    void nullProfileReturnsDefaultFactorAndNoDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();

        SearchSettings settings = SearchSettings.fromProfile(null, sink::add);

        assertThat(settings).isEqualTo(SearchSettings.DEFAULT);
        assertThat(settings.testDerankingFactor()).isCloseTo(0.7, within(0.001));
        assertThat(sink).isEmpty();
    }

    @Test
    void emptyPluginSettingsReturnsDefaultFactorAndNoDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of());

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings).isEqualTo(SearchSettings.DEFAULT);
        assertThat(sink).isEmpty();
    }

    @Test
    void absentSearchKeyReturnsDefaultFactorAndNoDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("other-plugin", Map.of("setting", 1)));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings).isEqualTo(SearchSettings.DEFAULT);
        assertThat(sink).isEmpty();
    }

    @Test
    void scalarSearchKeyEmitsMalformedDiagnosticAndReturnsDefault() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", "default"));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings).isEqualTo(SearchSettings.DEFAULT);
        assertThat(sink).hasSize(1);
        assertDiagnosticShape(sink.get(0));
        assertThat(sink.get(0).message()).contains("pluginSettings.search must be a Map")
                .contains("String");
    }

    @Test
    void listSearchKeyEmitsMalformedDiagnosticAndReturnsDefault() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", List.of("default")));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings).isEqualTo(SearchSettings.DEFAULT);
        assertThat(sink).hasSize(1);
        assertDiagnosticShape(sink.get(0));
        assertThat(sink.get(0).message()).contains("List");
    }

    @Test
    void absentFactorKeyReturnsDefaultAndNoDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of("otherKey", 1)));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings).isEqualTo(SearchSettings.DEFAULT);
        assertThat(sink).isEmpty();
    }

    @Test
    void stringFactorEmitsMalformedDiagnosticWithTypeInfoAndReturnsDefault() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of("testDerankingFactor", "fast")));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings).isEqualTo(SearchSettings.DEFAULT);
        assertThat(sink).hasSize(1);
        assertDiagnosticShape(sink.get(0));
        assertThat(sink.get(0).message())
                .contains("pluginSettings.search.testDerankingFactor must be a Number")
                .contains("String");
    }

    @Test
    void negativeFactorBelowZeroEmitsMalformedDiagnosticAndReturnsDefault() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of("testDerankingFactor", -0.5)));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings).isEqualTo(SearchSettings.DEFAULT);
        assertThat(sink).hasSize(1);
        assertDiagnosticShape(sink.get(0));
        assertThat(sink.get(0).message()).contains("below 0.0").contains("-0.5");
    }

    @Test
    void factorAboveOneEmitsMalformedDiagnosticAndReturnsDefault() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of("testDerankingFactor", 1.5)));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings).isEqualTo(SearchSettings.DEFAULT);
        assertThat(sink).hasSize(1);
        assertDiagnosticShape(sink.get(0));
        assertThat(sink.get(0).message()).contains("above 1.0").contains("1.5");
    }

    @Test
    void validFactorOfZeroReturnsSettingsWithFactorZeroAndNoDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of("testDerankingFactor", 0.0)));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings.testDerankingFactor()).isCloseTo(0.0, within(0.0001));
        assertThat(sink).isEmpty();
    }

    @Test
    void validFactorOfZeroPointFiveReturnsSettingsWithFactorZeroPointFive() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of("testDerankingFactor", 0.5)));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings.testDerankingFactor()).isCloseTo(0.5, within(0.0001));
        assertThat(sink).isEmpty();
    }

    @Test
    void validFactorOfOneReturnsSettingsWithFactorOne() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of("testDerankingFactor", 1.0)));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings.testDerankingFactor()).isCloseTo(1.0, within(0.0001));
        assertThat(sink).isEmpty();
    }

    @Test
    void integerFactorIsAcceptedAsNumber() {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfile profile = profile(Map.of("search", Map.of("testDerankingFactor", 1)));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings.testDerankingFactor()).isCloseTo(1.0, within(0.0001));
        assertThat(sink).isEmpty();
    }

    @Test
    void unknownSubkeyUnderSearchIsSilentlyIgnored() {
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> searchMap = new HashMap<>();
        searchMap.put("unknownKey", 42);
        searchMap.put("testDerankingFactor", 0.5);
        ProjectProfile profile = profile(Map.of("search", searchMap));

        SearchSettings settings = SearchSettings.fromProfile(profile, sink::add);

        assertThat(settings.testDerankingFactor()).isCloseTo(0.5, within(0.0001));
        assertThat(sink).isEmpty();
    }

    private static void assertDiagnosticShape(Diagnostic d) {
        assertThat(d.code()).isEqualTo("search.malformed_settings");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("search");
        assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.recommendedAction())
                .isEqualTo("Set pluginSettings.search.testDerankingFactor to a Number in [0.0, 1.0]; "
                        + "falling back to default 0.7.");
        // Search-time diagnostic is not tied to any artifact and carries no
        // additional evidence beyond the recommendedAction (REVIEW-5 I2).
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
    }

    private static ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), null);
    }
}
