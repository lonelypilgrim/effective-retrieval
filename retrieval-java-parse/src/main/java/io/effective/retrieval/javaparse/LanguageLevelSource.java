package io.effective.retrieval.javaparse;

/**
 * Feature 241 (FR-001, D5): the signal from which the Java language level was resolved, in precedence
 * order. Recorded on the {@code java.parse.language-level} diagnostic so every auto-decision is visible.
 */
public enum LanguageLevelSource {
    /** {@code java-parse.languageLevel} profile setting (when not {@code auto}). */
    PROFILE,
    /** Maven compiler {@code release}/{@code source}/{@code target} (properties or plugin config). */
    MAVEN,
    /** The running JDK major version (also emits the host-fallback honesty WARN, FR-020). */
    RUNTIME_JDK,
    /** The parser backend's latest supported level (no other signal). */
    PARSER_LATEST
}
