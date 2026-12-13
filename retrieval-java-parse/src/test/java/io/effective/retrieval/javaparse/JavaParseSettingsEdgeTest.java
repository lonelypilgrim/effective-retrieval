package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 241 (FR-012, contracts/java-parse-settings.md): the {@link JavaParseSettings} edge branches NOT
 * already covered by {@link JavaParseSettingsTest} — case-insensitive enum parsing, whitespace trimming,
 * blank-string defaulting, the {@code explicitLanguageLevel()} accessor logic, list-element trimming, a
 * null/blank list element, and the exact observed-value wording in the malformed-enum diagnostic detail.
 */
class JavaParseSettingsEdgeTest {

    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private ProjectProfile profileWith(Map<String, Object> block) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(JavaParseSettings.KEY, block), List.of(), Map.of(), "gen");
    }

    private JavaParseSettings parse(Map<String, Object> block) {
        return JavaParseSettings.from(profileWith(block), diagnostics::add);
    }

    @Test
    void asmActivationIsCaseInsensitiveAndTrimmed() {
        assertThat(parse(Map.of("enrichers", Map.of("asm", "ON"))).asmActivation())
                .isEqualTo(JavaParseSettings.EnricherActivation.ON);
        diagnostics.clear();
        assertThat(parse(Map.of("enrichers", Map.of("asm", " Off "))).asmActivation())
                .isEqualTo(JavaParseSettings.EnricherActivation.OFF);
        diagnostics.clear();
        assertThat(parse(Map.of("enrichers", Map.of("asm", "AuTo"))).asmActivation())
                .isEqualTo(JavaParseSettings.EnricherActivation.AUTO);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void symbolSolverActivationIsCaseInsensitive() {
        assertThat(parse(Map.of("enrichers", Map.of("symbolSolver", "ON"))).symbolSolverOverride())
                .contains(Boolean.TRUE);
        diagnostics.clear();
        assertThat(parse(Map.of("enrichers", Map.of("symbolSolver", " off "))).symbolSolverOverride())
                .contains(Boolean.FALSE);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void languageLevelStringIsTrimmed() {
        // A non-blank string is trimmed; "  21  " becomes the explicit token "21".
        JavaParseSettings settings = parse(Map.of("languageLevel", "  21  "));
        assertThat(settings.languageLevel()).isEqualTo("21");
        assertThat(settings.explicitLanguageLevel()).contains("21");
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void blankLanguageLevelStringDefaultsToAutoWithOneWarn() {
        // A blank (whitespace-only) string is NOT a valid non-blank String -> default + one WARN.
        JavaParseSettings settings = parse(new LinkedHashMap<>(Map.of("languageLevel", "   ")));
        assertThat(settings.languageLevel()).isEqualTo("auto");
        assertThat(settings.explicitLanguageLevel()).isEmpty();
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse.languageLevel");
    }

    @Test
    void explicitLanguageLevelAccessorIsEmptyForAutoCaseInsensitively() {
        // "auto" (any case) is the auto sentinel => no explicit level surfaced, no diagnostic.
        assertThat(parse(Map.of("languageLevel", "AUTO")).explicitLanguageLevel()).isEmpty();
        assertThat(parse(Map.of("languageLevel", "auto")).explicitLanguageLevel()).isEmpty();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void bytecodeRootElementsAreTrimmed() {
        JavaParseSettings settings = parse(Map.of("bytecodeRoots",
                Arrays.asList("  target/classes  ", "build/classes")));
        assertThat(settings.bytecodeRoots()).containsExactly("target/classes", "build/classes");
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void nullListElementIsRejectedWithOneWarnAndEmptyList() {
        // A null element is neither a String nor non-blank => the whole list defaults to empty + one WARN
        // whose observed value reads "null".
        List<Object> withNull = new ArrayList<>();
        withNull.add("a.jar");
        withNull.add(null);
        JavaParseSettings settings = parse(new LinkedHashMap<>(Map.of("dependencyJars", withNull)));
        assertThat(settings.dependencyJars()).isEmpty();
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("key", "java-parse.dependencyJars");
        assertThat(diagnostics.get(0).details()).containsEntry("value", "null");
    }

    @Test
    void blankListElementIsRejected() {
        JavaParseSettings settings = parse(new LinkedHashMap<>(Map.of(
                "bytecodeRoots", Arrays.asList("ok", "  "))));
        assertThat(settings.bytecodeRoots()).isEmpty();
        assertThat(diagnostics).hasSize(1);
    }

    @Test
    void malformedStringEnumDiagnosticQuotesTheObservedStringValue() {
        // For a STRING that is not a valid enum value, the observed detail is quoted ('maybe'), unlike a
        // wrong-TYPE value which reports the type name.
        parse(new LinkedHashMap<>(Map.of("enrichers", Map.of("asm", "maybe"))));
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("value", "'maybe'");
    }

    @Test
    void malformedAsmNonStringTypeReportsTypeNameNotQuoted() {
        // A non-string asm value reports the simple type name (Integer), not a quoted string.
        parse(new LinkedHashMap<>(Map.of("enrichers", Map.of("asm", 5))));
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0).details()).containsEntry("value", "Integer");
    }

    @Test
    void defaultSingletonIsAllAutoEmptyAndStable() {
        // The DEFAULT singleton encodes the absent-block posture used throughout the seam.
        JavaParseSettings d = JavaParseSettings.DEFAULT;
        assertThat(d.languageLevel()).isEqualTo("auto");
        assertThat(d.explicitLanguageLevel()).isEmpty();
        assertThat(d.backend()).isEqualTo("javaparser");
        assertThat(d.asmActivation()).isEqualTo(JavaParseSettings.EnricherActivation.AUTO);
        assertThat(d.symbolSolverOverride()).isEmpty();
        assertThat(d.bytecodeRoots()).isEmpty();
        assertThat(d.dependencyJars()).isEmpty();
        assertThat(d.parseCacheMaxEntries()).isEqualTo(JavaParseSettings.DEFAULT_PARSE_CACHE_MAX_ENTRIES);
    }
}
