package io.effective.retrieval.javaparse;

import com.github.javaparser.ParserConfiguration.LanguageLevel;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 241 (FR-001/FR-019/FR-020, D5): resolves the Java language level by precedence and records
 * each decision as a diagnostic.
 *
 * <p>Precedence (highest first):
 * <ol>
 *   <li>{@code PROFILE} — {@code java-parse.languageLevel} when not {@code auto}.</li>
 *   <li>{@code MAVEN} — {@code maven.compiler.release} else {@code .source}/{@code .target}, read from
 *       BOTH the pom {@code <properties>} and the {@code maven-compiler-plugin} {@code <configuration>}.</li>
 *   <li>{@code RUNTIME_JDK} — the running JDK major (also emits the host-fallback honesty WARN).</li>
 *   <li>{@code PARSER_LATEST} — the backend's latest supported level.</li>
 * </ol>
 *
 * <p>A requested level above the backend's latest supported level is defensively clamped to the latest
 * supported level with an {@code java.parse.unsupported_language_level} WARN, so the seam never
 * silently parses at a different level than reported.
 */
public final class JavaLanguageLevelResolver {

    /** The backend's latest supported concrete level (JavaParser 3.28.2 supports through Java 26). */
    public static final LanguageLevel PARSER_LATEST_LEVEL = LanguageLevel.JAVA_26;

    private static final int PARSER_LATEST_MAJOR = 26;

    /** Resolution outcome: the chosen level, the signal, and the decision diagnostics. */
    public record Resolution(LanguageLevel level, LanguageLevelSource source, List<Diagnostic> diagnostics) {
        public Resolution {
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        }
    }

    /**
     * Resolve the language level.
     *
     * @param profileLevel the {@code java-parse.languageLevel} value (a major like {@code "21"} or
     *                      {@code "auto"}/{@code null}); takes precedence when an explicit level
     * @param mavenMajor   the Maven compiler major (release/source/target), or empty
     * @param runtimeMajor the running JDK feature version (e.g. {@code Runtime.version().feature()})
     * @param generationId the run generation id stamped on diagnostics
     */
    public Resolution resolve(String profileLevel, Optional<Integer> mavenMajor, int runtimeMajor,
            String generationId) {
        List<Diagnostic> diagnostics = new ArrayList<>();

        Optional<Integer> profileMajor = parseMajor(profileLevel);
        if (profileMajor.isPresent()) {
            return finish(profileMajor.get(), LanguageLevelSource.PROFILE, generationId, diagnostics);
        }
        if (mavenMajor.isPresent()) {
            return finish(mavenMajor.get(), LanguageLevelSource.MAVEN, generationId, diagnostics);
        }
        // RUNTIME_JDK fallback: honest WARN that host-derived level may over-accept syntax (FR-020).
        diagnostics.add(new Diagnostic(JavaParseDiagnosticCodes.LANGUAGE_LEVEL_HOST_FALLBACK,
                DiagnosticSeverity.WARN,
                "Java language level " + runtimeMajor + " was derived from the running JDK; no profile or "
                        + "Maven compiler signal was found. This may accept syntax the indexed project "
                        + "cannot actually contain.",
                List.of(), "retrieval-profile.yml", List.of(),
                "Set java-parse.languageLevel or maven.compiler.release to the project's true level.",
                generationId, JavaParseDiagnosticCodes.PRODUCER,
                Map.of("level", String.valueOf(runtimeMajor), "note", "may-overaccept")));
        return finish(runtimeMajor, LanguageLevelSource.RUNTIME_JDK, generationId, diagnostics);
    }

    private Resolution finish(int requestedMajor, LanguageLevelSource source, String generationId,
            List<Diagnostic> diagnostics) {
        int effectiveMajor = requestedMajor;
        if (requestedMajor > PARSER_LATEST_MAJOR) {
            // Defensive clamp (FR-019): never silently parse at a different level than reported.
            diagnostics.add(new Diagnostic(JavaParseDiagnosticCodes.UNSUPPORTED_LANGUAGE_LEVEL,
                    DiagnosticSeverity.WARN,
                    "Requested Java language level " + requestedMajor + " exceeds the parser's latest "
                            + "supported level " + PARSER_LATEST_MAJOR + "; parsing at " + PARSER_LATEST_MAJOR + ".",
                    List.of(), "retrieval-profile.yml", List.of(),
                    "Upgrade the parser backend or lower the requested level.",
                    generationId, JavaParseDiagnosticCodes.PRODUCER,
                    Map.of("requested", String.valueOf(requestedMajor),
                            "resolved", String.valueOf(PARSER_LATEST_MAJOR))));
            effectiveMajor = PARSER_LATEST_MAJOR;
            source = LanguageLevelSource.PARSER_LATEST;
        }
        LanguageLevel level = toLanguageLevel(effectiveMajor);
        diagnostics.add(new Diagnostic(JavaParseDiagnosticCodes.LANGUAGE_LEVEL, DiagnosticSeverity.INFO,
                "Resolved Java language level " + effectiveMajor + " (source: " + source + ").",
                List.of(), "retrieval-profile.yml", List.of(),
                "Set java-parse.languageLevel to override the resolved level.",
                generationId, JavaParseDiagnosticCodes.PRODUCER,
                Map.of("level", String.valueOf(effectiveMajor), "source", source.name())));
        return new Resolution(level, source, diagnostics);
    }

    /** Parse a major-version token ({@code "21"}, {@code "1.8"}, {@code "auto"}, null). */
    static Optional<Integer> parseMajor(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || trimmed.equalsIgnoreCase("auto")) {
            return Optional.empty();
        }
        // "1.8" → 8 (legacy compiler form); "8"/"21" → as-is.
        if (trimmed.startsWith("1.")) {
            trimmed = trimmed.substring(2);
        }
        try {
            int major = Integer.parseInt(trimmed);
            return major > 0 ? Optional.of(major) : Optional.empty();
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    /** Map a Java major version to the nearest JavaParser concrete level (clamped to the supported span). */
    static LanguageLevel toLanguageLevel(int major) {
        return switch (major) {
            case 1, 2, 3, 4, 5, 6 -> LanguageLevel.JAVA_5;
            case 7 -> LanguageLevel.JAVA_7;
            case 8 -> LanguageLevel.JAVA_8;
            case 9 -> LanguageLevel.JAVA_9;
            case 10 -> LanguageLevel.JAVA_10;
            case 11 -> LanguageLevel.JAVA_11;
            case 12 -> LanguageLevel.JAVA_12;
            case 13 -> LanguageLevel.JAVA_13;
            case 14 -> LanguageLevel.JAVA_14;
            case 15 -> LanguageLevel.JAVA_15;
            case 16 -> LanguageLevel.JAVA_16;
            case 17 -> LanguageLevel.JAVA_17;
            case 18 -> LanguageLevel.JAVA_18;
            case 19 -> LanguageLevel.JAVA_19;
            case 20 -> LanguageLevel.JAVA_20;
            case 21 -> LanguageLevel.JAVA_21;
            case 22 -> LanguageLevel.JAVA_22;
            case 23 -> LanguageLevel.JAVA_23;
            case 24 -> LanguageLevel.JAVA_24;
            case 25 -> LanguageLevel.JAVA_25;
            default -> PARSER_LATEST_LEVEL;
        };
    }
}
