package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PluginSettingsReaderGoldenTest {

    @Test
    void validNumberReturnsCoercedValueWithNoDiagnostic() {
        PluginSettingsReader<Double> reader = PluginSettingsReader.<Double>builder("demo")
                .key("factor")
                .type(Number.class, raw -> ((Number) raw).doubleValue())
                .range(0.0, 1.0)
                .defaultValue(0.7)
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        double value = reader.read(Map.of("factor", 0.5), sink::add);

        assertThat(value).isCloseTo(0.5, within(0.0001));
        assertThat(sink).isEmpty();
    }

    @Test
    void absentKeyReturnsDefaultWithNoDiagnostic() {
        PluginSettingsReader<Double> reader = PluginSettingsReader.<Double>builder("demo")
                .key("factor")
                .type(Number.class, raw -> ((Number) raw).doubleValue())
                .defaultValue(0.7)
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        double value = reader.read(Map.of(), sink::add);

        assertThat(value).isCloseTo(0.7, within(0.0001));
        assertThat(sink).isEmpty();
    }

    @Test
    void wrongTypeEmitsMalformedSettingsAndReturnsDefault() {
        PluginSettingsReader<Double> reader = PluginSettingsReader.<Double>builder("demo")
                .key("factor")
                .type(Number.class, raw -> ((Number) raw).doubleValue())
                .defaultValue(0.7)
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        double value = reader.read(Map.of("factor", "fast"), sink::add);

        assertThat(value).isCloseTo(0.7, within(0.0001));
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("demo.malformed_settings");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("demo");
        assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.message()).contains("must be a Number").contains("String");
        assertThat(d.recommendedAction()).contains("falling back to default");
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
        // REVIEW-4 I1: details map carries key + observed type for machine consumers.
        assertThat(d.details()).containsEntry("key", "pluginSettings.demo.factor");
        assertThat(d.details()).containsEntry("observedType", "String");
    }

    @Test
    void aboveRangeEmitsMalformedSettingsAndReturnsDefault() {
        PluginSettingsReader<Double> reader = PluginSettingsReader.<Double>builder("demo")
                .key("factor")
                .type(Number.class, raw -> ((Number) raw).doubleValue())
                .range(0.0, 1.0)
                .defaultValue(0.7)
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        double value = reader.read(Map.of("factor", 1.5), sink::add);

        assertThat(value).isCloseTo(0.7, within(0.0001));
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.message()).contains("out of range").contains("1.5");
    }

    @Test
    void belowRangeEmitsMalformedSettingsAndReturnsDefault() {
        PluginSettingsReader<Double> reader = PluginSettingsReader.<Double>builder("demo")
                .key("factor")
                .type(Number.class, raw -> ((Number) raw).doubleValue())
                .range(0.0, 1.0)
                .defaultValue(0.7)
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        double value = reader.read(Map.of("factor", -0.5), sink::add);

        assertThat(value).isCloseTo(0.7, within(0.0001));
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).message()).contains("out of range").contains("-0.5");
    }

    @Test
    void booleanTypePredicateAcceptsBooleanValue() {
        PluginSettingsReader<Boolean> reader = PluginSettingsReader.<Boolean>builder("demo")
                .key("enabled")
                .type(Boolean.class)
                .defaultValue(true)
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        boolean value = reader.read(Map.of("enabled", false), sink::add);

        assertThat(value).isFalse();
        assertThat(sink).isEmpty();
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void listTypePredicateAcceptsListValueWithoutElementTypeVerification() {
        // FR-025: only top-level instanceof check; element types not verified.
        PluginSettingsReader<List> reader = PluginSettingsReader.<List>builder("demo")
                .key("items")
                .type(List.class, raw -> (List) raw)
                .defaultValue(List.of())
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        List value = reader.read(Map.of("items", List.of(1, "two", 3.0)), sink::add);

        assertThat((List<Object>) value).containsExactly(1, "two", 3.0);
        assertThat(sink).isEmpty();
    }

    @Test
    void customPredicateRejectsValueWithDescription() {
        PluginSettingsReader<String> reader = PluginSettingsReader.<String>builder("demo")
                .key("flavor")
                .type(String.class)
                .predicate(s -> s.length() <= 5, "length <= 5")
                .defaultValue("ant")
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        String value = reader.read(Map.of("flavor", "longvalue"), sink::add);

        assertThat(value).isEqualTo("ant");
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).message()).contains("out of range").contains("length <= 5");
    }

    @Test
    void nullSettingsMapIsTreatedAsEmptyAndReturnsDefault() {
        PluginSettingsReader<Double> reader = PluginSettingsReader.<Double>builder("demo")
                .key("factor")
                .type(Number.class, raw -> ((Number) raw).doubleValue())
                .defaultValue(0.7)
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        double value = reader.read(null, sink::add);

        assertThat(value).isCloseTo(0.7, within(0.0001));
        assertThat(sink).isEmpty();
    }

    @Test
    void blankPluginIdInBuilderThrowsIllegalArgumentException() {
        assertThatThrownBy(() -> PluginSettingsReader.builder(""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("pluginId");
    }

    @Test
    void integerInputCoercesToDoubleViaCoercionFunction() {
        PluginSettingsReader<Double> reader = PluginSettingsReader.<Double>builder("demo")
                .key("factor")
                .type(Number.class, raw -> ((Number) raw).doubleValue())
                .range(0.0, 1.0)
                .defaultValue(0.7)
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        double value = reader.read(Map.of("factor", 1), sink::add);

        assertThat(value).isCloseTo(1.0, within(0.0001));
        assertThat(sink).isEmpty();
    }

    @Test
    void longInputCoercesToDoubleViaCoercionFunction() {
        PluginSettingsReader<Double> reader = PluginSettingsReader.<Double>builder("demo")
                .key("factor")
                .type(Number.class, raw -> ((Number) raw).doubleValue())
                .defaultValue(0.7)
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        double value = reader.read(Map.of("factor", Long.valueOf(0)), sink::add);

        assertThat(value).isCloseTo(0.0, within(0.0001));
        assertThat(sink).isEmpty();
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void listTypeWithNonListValueEmitsMalformedSettings() {
        // REVIEW-5 C2: spec edge case "PluginSettingsReader<List<String>> with
        // non-List value emits one malformed_settings diagnostic and returns
        // the default."
        PluginSettingsReader<List> reader = PluginSettingsReader.<List>builder("demo")
                .key("items")
                .type(List.class, raw -> (List) raw)
                .defaultValue(List.of("default-item"))
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        List value = reader.read(Map.of("items", "single-value"), sink::add);

        assertThat((List<Object>) value).containsExactly("default-item");
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.get(0);
        assertThat(d.code()).isEqualTo("demo.malformed_settings");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("demo");
        assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
        assertThat(d.generationId()).isEqualTo("artifacts-1");
        assertThat(d.message()).contains("must be a List").contains("String");
        assertThat(d.affectedArtifactIds()).isEmpty();
        assertThat(d.evidence()).isEmpty();
    }

    @Test
    void typeCoercionThrowingRuntimeExceptionEmitsCoercionFailureDiagnostic() {
        PluginSettingsReader<Integer> reader = PluginSettingsReader.<Integer>builder("demo")
                .key("intVal")
                .type(String.class, raw -> Integer.parseInt((String) raw))
                .defaultValue(42)
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        int value = reader.read(Map.of("intVal", "not-a-number"), sink::add);

        assertThat(value).isEqualTo(42);
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("demo.malformed_settings");
        assertThat(sink.get(0).message()).contains("coercion failed");
    }

    @Test
    void rangeBoundaryAtMinIsAccepted() {
        PluginSettingsReader<Double> reader = PluginSettingsReader.<Double>builder("demo")
                .key("factor")
                .type(Number.class, raw -> ((Number) raw).doubleValue())
                .range(0.0, 1.0)
                .defaultValue(0.7)
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        double value = reader.read(Map.of("factor", 0.0), sink::add);

        assertThat(value).isCloseTo(0.0, within(0.0001));
        assertThat(sink).isEmpty();
    }

    @Test
    void rangeBoundaryAtMaxIsAccepted() {
        PluginSettingsReader<Double> reader = PluginSettingsReader.<Double>builder("demo")
                .key("factor")
                .type(Number.class, raw -> ((Number) raw).doubleValue())
                .range(0.0, 1.0)
                .defaultValue(0.7)
                .build();
        List<Diagnostic> sink = new ArrayList<>();

        double value = reader.read(Map.of("factor", 1.0), sink::add);

        assertThat(value).isCloseTo(1.0, within(0.0001));
        assertThat(sink).isEmpty();
    }

    @Test
    void integerRangeAcceptsAndRejectsCorrectly() {
        PluginSettingsReader<Long> reader = PluginSettingsReader.<Long>builder("demo")
                .key("limit")
                .type(Number.class, raw -> ((Number) raw).longValue())
                .range(1L, 100L)
                .defaultValue(10L)
                .build();
        List<Diagnostic> sinkOk = new ArrayList<>();
        List<Diagnostic> sinkBad = new ArrayList<>();

        long ok = reader.read(Map.of("limit", 50), sinkOk::add);
        long bad = reader.read(Map.of("limit", 200), sinkBad::add);

        assertThat(ok).isEqualTo(50L);
        assertThat(sinkOk).isEmpty();
        assertThat(bad).isEqualTo(10L);
        assertThat(sinkBad).hasSize(1);
        assertThat(sinkBad.get(0).message()).contains("200").contains("[1, 100]");
    }

    @Test
    void nullDiagnosticSinkDoesNotThrowOnMalformedInput() {
        PluginSettingsReader<Double> reader = PluginSettingsReader.<Double>builder("demo")
                .key("factor")
                .type(Number.class, raw -> ((Number) raw).doubleValue())
                .defaultValue(0.7)
                .build();

        double value = reader.read(Map.of("factor", "bad"), null);

        assertThat(value).isCloseTo(0.7, within(0.0001));
    }
}
