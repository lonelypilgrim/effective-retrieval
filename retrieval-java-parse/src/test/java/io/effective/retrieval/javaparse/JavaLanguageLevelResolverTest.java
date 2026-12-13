package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.ParserConfiguration.LanguageLevel;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 241 T005 (FR-001/FR-019/FR-020): one case per precedence tier asserting the exact resolved
 * {level, source} and the {@code java.parse.language-level} diagnostic, plus the host-fallback WARN and
 * the defensive unsupported-level clamp.
 */
class JavaLanguageLevelResolverTest {

    private final JavaLanguageLevelResolver resolver = new JavaLanguageLevelResolver();

    @Test
    void profileLevelWinsOverEveryOtherSignal() {
        JavaLanguageLevelResolver.Resolution resolution =
                resolver.resolve("21", Optional.of(17), 25, "gen-1");

        assertThat(resolution.level()).isEqualTo(LanguageLevel.JAVA_21);
        assertThat(resolution.source()).isEqualTo(LanguageLevelSource.PROFILE);
        Diagnostic level = single(resolution.diagnostics(), JavaParseDiagnosticCodes.LANGUAGE_LEVEL);
        assertThat(level.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(level.details()).containsEntry("level", "21").containsEntry("source", "PROFILE");
        assertThat(codes(resolution.diagnostics()))
                .doesNotContain(JavaParseDiagnosticCodes.LANGUAGE_LEVEL_HOST_FALLBACK);
    }

    @Test
    void mavenLevelUsedWhenProfileAuto() {
        JavaLanguageLevelResolver.Resolution resolution =
                resolver.resolve("auto", Optional.of(17), 25, "gen-1");

        assertThat(resolution.level()).isEqualTo(LanguageLevel.JAVA_17);
        assertThat(resolution.source()).isEqualTo(LanguageLevelSource.MAVEN);
        assertThat(single(resolution.diagnostics(), JavaParseDiagnosticCodes.LANGUAGE_LEVEL).details())
                .containsEntry("level", "17").containsEntry("source", "MAVEN");
    }

    @Test
    void mavenLevelFromLegacyOnePointEightFormResolvesToEight() {
        // The MAVEN tier passes a major int (the detector parses "1.8" -> 8); here verify mapping.
        JavaLanguageLevelResolver.Resolution resolution =
                resolver.resolve(null, Optional.of(8), 25, "gen-1");

        assertThat(resolution.level()).isEqualTo(LanguageLevel.JAVA_8);
        assertThat(resolution.source()).isEqualTo(LanguageLevelSource.MAVEN);
    }

    @Test
    void runtimeJdkFallbackEmitsHostFallbackWarn() {
        JavaLanguageLevelResolver.Resolution resolution =
                resolver.resolve(null, Optional.empty(), 21, "gen-1");

        assertThat(resolution.level()).isEqualTo(LanguageLevel.JAVA_21);
        assertThat(resolution.source()).isEqualTo(LanguageLevelSource.RUNTIME_JDK);
        Diagnostic fallback =
                single(resolution.diagnostics(), JavaParseDiagnosticCodes.LANGUAGE_LEVEL_HOST_FALLBACK);
        assertThat(fallback.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(fallback.details()).containsEntry("level", "21");
    }

    @Test
    void levelAboveParserLatestIsDefensivelyClampedWithWarn() {
        JavaLanguageLevelResolver.Resolution resolution =
                resolver.resolve("99", Optional.empty(), 25, "gen-1");

        assertThat(resolution.level()).isEqualTo(JavaLanguageLevelResolver.PARSER_LATEST_LEVEL);
        assertThat(resolution.source()).isEqualTo(LanguageLevelSource.PARSER_LATEST);
        Diagnostic unsupported =
                single(resolution.diagnostics(), JavaParseDiagnosticCodes.UNSUPPORTED_LANGUAGE_LEVEL);
        assertThat(unsupported.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(unsupported.details()).containsEntry("requested", "99").containsEntry("resolved", "26");
    }

    private static Diagnostic single(List<Diagnostic> diagnostics, String code) {
        return diagnostics.stream().filter(d -> d.code().equals(code)).findFirst()
                .orElseThrow(() -> new AssertionError("missing diagnostic: " + code));
    }

    private static List<String> codes(List<Diagnostic> diagnostics) {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }
}
