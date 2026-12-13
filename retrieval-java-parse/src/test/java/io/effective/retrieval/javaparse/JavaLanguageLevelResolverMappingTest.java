package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.ParserConfiguration.LanguageLevel;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 241 (FR-001/FR-019): exhaustive coverage of the version-token parsing ({@code parseMajor})
 * and major-to-{@link LanguageLevel} mapping ({@code toLanguageLevel}) branches, plus precedence-tier
 * fall-through cases NOT covered by {@link JavaLanguageLevelResolverTest}. Each test pins a DISTINCT
 * branch with exact assertions on the resolved level, the source tier, and the emitted diagnostics
 * (TQ-001/TQ-003).
 */
class JavaLanguageLevelResolverMappingTest {

    private final JavaLanguageLevelResolver resolver = new JavaLanguageLevelResolver();

    // --- parseMajor token forms -------------------------------------------------------------

    @Test
    void parseMajorRejectsNullEmptyAndAuto() {
        assertThat(JavaLanguageLevelResolver.parseMajor(null)).isEmpty();
        assertThat(JavaLanguageLevelResolver.parseMajor("")).isEmpty();
        assertThat(JavaLanguageLevelResolver.parseMajor("   ")).isEmpty();
        assertThat(JavaLanguageLevelResolver.parseMajor("auto")).isEmpty();
        assertThat(JavaLanguageLevelResolver.parseMajor("AUTO")).isEmpty();
        assertThat(JavaLanguageLevelResolver.parseMajor(" Auto ")).isEmpty();
    }

    @Test
    void parseMajorAcceptsPlainAndLegacyOnePointForms() {
        assertThat(JavaLanguageLevelResolver.parseMajor("21")).contains(21);
        assertThat(JavaLanguageLevelResolver.parseMajor("8")).contains(8);
        assertThat(JavaLanguageLevelResolver.parseMajor(" 17 ")).contains(17);
        // Legacy "1.N" compiler form collapses to N.
        assertThat(JavaLanguageLevelResolver.parseMajor("1.8")).contains(8);
        assertThat(JavaLanguageLevelResolver.parseMajor("1.6")).contains(6);
    }

    @Test
    void parseMajorRejectsGarbageNonNumericAndNonPositive() {
        assertThat(JavaLanguageLevelResolver.parseMajor("twenty-one")).isEmpty();
        assertThat(JavaLanguageLevelResolver.parseMajor("17.0.2")).isEmpty();
        assertThat(JavaLanguageLevelResolver.parseMajor("0")).isEmpty();
        assertThat(JavaLanguageLevelResolver.parseMajor("-8")).isEmpty();
        // "1." collapses to "" then fails parse -> empty (not an exception).
        assertThat(JavaLanguageLevelResolver.parseMajor("1.")).isEmpty();
    }

    // --- toLanguageLevel full mapping -------------------------------------------------------

    @Test
    void lowMajorsCollapseToJava5() {
        // 1..6 all map to the parser's floor (JAVA_5).
        for (int major : new int[] {1, 2, 3, 4, 5, 6}) {
            assertThat(JavaLanguageLevelResolver.toLanguageLevel(major))
                    .as("major %d", major)
                    .isEqualTo(LanguageLevel.JAVA_5);
        }
    }

    @Test
    void eachConcreteMajorMapsToItsOwnLanguageLevel() {
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(7)).isEqualTo(LanguageLevel.JAVA_7);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(8)).isEqualTo(LanguageLevel.JAVA_8);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(9)).isEqualTo(LanguageLevel.JAVA_9);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(10)).isEqualTo(LanguageLevel.JAVA_10);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(11)).isEqualTo(LanguageLevel.JAVA_11);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(12)).isEqualTo(LanguageLevel.JAVA_12);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(13)).isEqualTo(LanguageLevel.JAVA_13);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(14)).isEqualTo(LanguageLevel.JAVA_14);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(15)).isEqualTo(LanguageLevel.JAVA_15);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(16)).isEqualTo(LanguageLevel.JAVA_16);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(17)).isEqualTo(LanguageLevel.JAVA_17);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(18)).isEqualTo(LanguageLevel.JAVA_18);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(19)).isEqualTo(LanguageLevel.JAVA_19);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(20)).isEqualTo(LanguageLevel.JAVA_20);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(21)).isEqualTo(LanguageLevel.JAVA_21);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(22)).isEqualTo(LanguageLevel.JAVA_22);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(23)).isEqualTo(LanguageLevel.JAVA_23);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(24)).isEqualTo(LanguageLevel.JAVA_24);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(25)).isEqualTo(LanguageLevel.JAVA_25);
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(26))
                .isEqualTo(JavaLanguageLevelResolver.PARSER_LATEST_LEVEL);
    }

    @Test
    void majorAboveLatestSaturatesToParserLatestInMapping() {
        // The mapping default arm saturates; the resolver applies the clamp + WARN separately.
        assertThat(JavaLanguageLevelResolver.toLanguageLevel(99))
                .isEqualTo(JavaLanguageLevelResolver.PARSER_LATEST_LEVEL);
    }

    // --- precedence fall-through ------------------------------------------------------------

    @Test
    void garbageProfileLevelFallsThroughToMavenTier() {
        // A non-numeric profile token is NOT an explicit level, so MAVEN wins (not RUNTIME_JDK).
        JavaLanguageLevelResolver.Resolution resolution =
                resolver.resolve("not-a-level", Optional.of(11), 25, "gen-9");

        assertThat(resolution.level()).isEqualTo(LanguageLevel.JAVA_11);
        assertThat(resolution.source()).isEqualTo(LanguageLevelSource.MAVEN);
        assertThat(codes(resolution.diagnostics()))
                .doesNotContain(JavaParseDiagnosticCodes.LANGUAGE_LEVEL_HOST_FALLBACK);
    }

    @Test
    void garbageProfileAndNoMavenFallsThroughToRuntimeJdk() {
        JavaLanguageLevelResolver.Resolution resolution =
                resolver.resolve("garbage", Optional.empty(), 24, "gen-9");

        assertThat(resolution.level()).isEqualTo(LanguageLevel.JAVA_24);
        assertThat(resolution.source()).isEqualTo(LanguageLevelSource.RUNTIME_JDK);
        Diagnostic fallback =
                single(resolution.diagnostics(), JavaParseDiagnosticCodes.LANGUAGE_LEVEL_HOST_FALLBACK);
        assertThat(fallback.details()).containsEntry("level", "24").containsEntry("note", "may-overaccept");
    }

    @Test
    void legacyOnePointEightProfileTokenResolvesToJava8ViaProfileTier() {
        JavaLanguageLevelResolver.Resolution resolution =
                resolver.resolve("1.8", Optional.of(21), 25, "gen-9");

        // "1.8" is an explicit (parseable) PROFILE token -> wins over Maven, maps to JAVA_8.
        assertThat(resolution.level()).isEqualTo(LanguageLevel.JAVA_8);
        assertThat(resolution.source()).isEqualTo(LanguageLevelSource.PROFILE);
        assertThat(single(resolution.diagnostics(), JavaParseDiagnosticCodes.LANGUAGE_LEVEL).details())
                .containsEntry("level", "8").containsEntry("source", "PROFILE");
    }

    @Test
    void exactlyParserLatestIsNotClamped() {
        JavaLanguageLevelResolver.Resolution resolution =
                resolver.resolve("26", Optional.empty(), 25, "gen-9");

        assertThat(resolution.level()).isEqualTo(JavaLanguageLevelResolver.PARSER_LATEST_LEVEL);
        // Boundary: 26 == PARSER_LATEST_MAJOR, so it is the PROFILE tier, NOT a clamp.
        assertThat(resolution.source()).isEqualTo(LanguageLevelSource.PROFILE);
        assertThat(codes(resolution.diagnostics()))
                .doesNotContain(JavaParseDiagnosticCodes.UNSUPPORTED_LANGUAGE_LEVEL);
    }

    @Test
    void clampSwitchesSourceToParserLatestAndKeepsLevelDiagnosticConsistent() {
        // A Maven-tier request above latest is clamped: the resolved source flips to PARSER_LATEST and the
        // INFO level diagnostic reports the clamped major + the PARSER_LATEST source (not MAVEN).
        JavaLanguageLevelResolver.Resolution resolution =
                resolver.resolve(null, Optional.of(50), 25, "gen-9");

        assertThat(resolution.source()).isEqualTo(LanguageLevelSource.PARSER_LATEST);
        Diagnostic clamp =
                single(resolution.diagnostics(), JavaParseDiagnosticCodes.UNSUPPORTED_LANGUAGE_LEVEL);
        assertThat(clamp.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(clamp.details()).containsEntry("requested", "50").containsEntry("resolved", "26");
        Diagnostic level = single(resolution.diagnostics(), JavaParseDiagnosticCodes.LANGUAGE_LEVEL);
        assertThat(level.details()).containsEntry("level", "26").containsEntry("source", "PARSER_LATEST");
    }

    @Test
    void generationIdIsStampedOnEveryEmittedDiagnostic() {
        JavaLanguageLevelResolver.Resolution resolution =
                resolver.resolve(null, Optional.empty(), 99, "run-abc");

        // RUNTIME_JDK fallback (host WARN) + clamp WARN + level INFO are all stamped with the same gen id.
        assertThat(resolution.diagnostics()).isNotEmpty();
        assertThat(resolution.diagnostics()).allSatisfy(d ->
                assertThat(d.generationId()).isEqualTo("run-abc"));
        assertThat(resolution.diagnostics()).allSatisfy(d ->
                assertThat(d.producer()).isEqualTo(JavaParseDiagnosticCodes.PRODUCER));
    }

    private static Diagnostic single(List<Diagnostic> diagnostics, String code) {
        return diagnostics.stream().filter(d -> d.code().equals(code)).findFirst()
                .orElseThrow(() -> new AssertionError("missing diagnostic: " + code));
    }

    private static List<String> codes(List<Diagnostic> diagnostics) {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }
}
