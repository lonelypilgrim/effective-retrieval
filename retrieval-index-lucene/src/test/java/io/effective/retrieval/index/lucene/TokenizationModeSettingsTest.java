package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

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
 * Feature 351 (FR-009/FR-010, T011): parsing {@code pluginSettings.search.tokenization}.
 *
 * <p>The distinction this class exists to pin is <b>absent vs present-but-unusable</b>. An absent key
 * returns the default and says NOTHING — warning every project that never opted in would make the
 * diagnostic worthless. A key that is present but cannot be used returns the default and says so
 * exactly once, because the operator wrote something and it is not taking effect.
 */
class TokenizationModeSettingsTest {
    // These assertions mean "an absent/malformed value falls back to THE DEFAULT", not "to legacy".
    // They were written against TokenizationMode.LEGACY and all broke together when the default was
    // flipped to IDENTIFIER_AWARE on measured evidence -- a signal that they were pinning the wrong
    // symbol. Asserting DEFAULT states the fallback contract they are actually about; the two
    // assertions that are genuinely ABOUT the legacy value keep naming it literally.


    @Test
    void anAbsentKeyReturnsTheDefaultAndEmitsNoDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();

        SearchSettings settings = SearchSettings.fromProfile(profile(Map.of("search", Map.of())), sink::add);

        assertThat(settings.tokenization()).isEqualTo(TokenizationMode.DEFAULT);
        assertThat(sink).isEmpty();
    }

    @Test
    void aNullProfileReturnsTheDefaultModeAndEmitsNoDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();

        assertThat(SearchSettings.fromProfile(null, sink::add).tokenization())
                .isEqualTo(TokenizationMode.DEFAULT);
        assertThat(sink).isEmpty();
    }

    @Test
    void theLegacyWireValueParsesAndEmitsNoDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();

        SearchSettings settings = SearchSettings.fromProfile(withTokenization("legacy"), sink::add);

        // Explicitly ABOUT the legacy value: it must stay literal, not follow the default.
        assertThat(settings.tokenization()).isEqualTo(TokenizationMode.LEGACY);
        assertThat(sink).isEmpty();
    }

    @Test
    void theIdentifierAwareWireValueParsesAndEmitsNoDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();

        SearchSettings settings = SearchSettings.fromProfile(withTokenization("identifier-aware"), sink::add);

        assertThat(settings.tokenization()).isEqualTo(TokenizationMode.IDENTIFIER_AWARE);
        assertThat(sink).isEmpty();
    }

    /** Surrounding whitespace is a formatting accident in YAML, not a different value. */
    @Test
    void surroundingWhitespaceIsTrimmedRatherThanRejected() {
        List<Diagnostic> sink = new ArrayList<>();

        assertThat(SearchSettings.fromProfile(withTokenization("  identifier-aware  "), sink::add).tokenization())
                .isEqualTo(TokenizationMode.IDENTIFIER_AWARE);
        assertThat(sink).isEmpty();
    }

    /**
     * <b>{@code true} is malformed, not a synonym for {@code identifier-aware}.</b> The setting names
     * one of two analysis shapes; a boolean cannot say which, and accepting it would make the profile
     * ambiguous about the very value the index is stamped with.
     */
    /**
     * FR-010 names {@code null} as PRESENT-but-unusable, not as absent. The distinction is invisible
     * to {@code get(key) == null}, which is what the first implementation used: an operator who wrote
     * {@code tokenization:} with no value got silence, identical to a project that never opted in, and
     * their index was built under a mode they did not choose with nothing said about it.
     *
     * <p>This is the one malformed case that CANNOT be caught by the observed-VALUE assertions below,
     * because there is no value to report — only the fact of the key. Caught by the diff gate, not by
     * the seven sibling cases already here, every one of which passes a non-null value.
     */
    @Test
    void aPresentButNullValueIsMalformedRatherThanTreatedAsAbsent() {
        List<Diagnostic> sink = new ArrayList<>();

        SearchSettings settings = SearchSettings.fromProfile(withTokenization(null), sink::add);

        assertThat(settings.tokenization()).isEqualTo(TokenizationMode.DEFAULT);
        assertThat(sink).hasSize(1);
        Diagnostic diagnostic = sink.get(0);
        assertThat(diagnostic.code()).isEqualTo("search.malformed_settings");
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diagnostic.details())
                .containsEntry("key", "pluginSettings.search.tokenization")
                .containsEntry("observedType", "null");
    }

    @Test
    void aBooleanIsMalformedAndReportsItsObservedType() {
        List<Diagnostic> sink = new ArrayList<>();

        SearchSettings settings = SearchSettings.fromProfile(withTokenization(true), sink::add);

        assertThat(settings.tokenization()).isEqualTo(TokenizationMode.DEFAULT);
        assertThat(sink).hasSize(1);
        Diagnostic diagnostic = sink.get(0);
        assertThat(diagnostic.code()).isEqualTo("search.malformed_settings");
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diagnostic.producer()).isEqualTo("search");
        assertThat(diagnostic.sourceLocation()).isEqualTo("retrieval-profile.yml");
        assertThat(diagnostic.details())
                .containsEntry("key", "pluginSettings.search.tokenization")
                .containsEntry("observedType", "Boolean");
        assertThat(diagnostic.recommendedAction())
                .contains("legacy | identifier-aware")
                .contains("a string, not a boolean")
                .contains("requires a re-index");
    }

    /** A near-miss spelling. Parsing is case-sensitive so the accepted form is unambiguous. */
    @Test
    void aCamelCasedSpellingIsMalformedAndReportsItsObservedValue() {
        List<Diagnostic> sink = new ArrayList<>();

        SearchSettings settings = SearchSettings.fromProfile(withTokenization("identifierAware"), sink::add);

        assertThat(settings.tokenization()).isEqualTo(TokenizationMode.DEFAULT);
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).details())
                .containsEntry("key", "pluginSettings.search.tokenization")
                .containsEntry("observedValue", "identifierAware");
        assertThat(sink.get(0).message()).contains("identifierAware");
    }

    @Test
    void aTitleCasedSpellingIsMalformedBecauseParsingIsCaseSensitive() {
        List<Diagnostic> sink = new ArrayList<>();

        assertThat(SearchSettings.fromProfile(withTokenization("Identifier-Aware"), sink::add).tokenization())
                .isEqualTo(TokenizationMode.DEFAULT);
        assertThat(sink).hasSize(1);
    }

    @Test
    void anEmptyStringIsMalformedRatherThanTreatedAsAbsent() {
        List<Diagnostic> sink = new ArrayList<>();

        assertThat(SearchSettings.fromProfile(withTokenization(""), sink::add).tokenization())
                .isEqualTo(TokenizationMode.DEFAULT);
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).details()).containsEntry("observedValue", "");
    }

    @Test
    void aBlankStringIsMalformedRatherThanTreatedAsAbsent() {
        List<Diagnostic> sink = new ArrayList<>();

        assertThat(SearchSettings.fromProfile(withTokenization("   "), sink::add).tokenization())
                .isEqualTo(TokenizationMode.DEFAULT);
        assertThat(sink).hasSize(1);
    }

    @Test
    void aMapIsMalformedAndReportsTheCollapsedTypeName() {
        List<Diagnostic> sink = new ArrayList<>();

        assertThat(SearchSettings.fromProfile(withTokenization(Map.of("a", 1)), sink::add).tokenization())
                .isEqualTo(TokenizationMode.DEFAULT);
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).details()).containsEntry("observedType", "Map");
    }

    @Test
    void aListIsMalformedAndReportsTheCollapsedTypeName() {
        List<Diagnostic> sink = new ArrayList<>();

        assertThat(SearchSettings.fromProfile(withTokenization(List.of("legacy")), sink::add).tokenization())
                .isEqualTo(TokenizationMode.DEFAULT);
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).details()).containsEntry("observedType", "List");
    }

    /**
     * Per-key independence: a malformed {@code tokenization} must not perturb its siblings, and a
     * malformed sibling must not perturb it. Without this, one bad key could silently reset a
     * profile's whole search configuration.
     */
    @Test
    void aMalformedTokenizationLeavesEverySiblingKeyIntact() {
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> search = new HashMap<>();
        search.put("tokenization", 42);
        search.put("testDerankingFactor", 0.25);
        search.put("affixSuffixes", List.of("gateway"));
        search.put("fieldWeights", Map.of("heading", 9.0));

        SearchSettings settings = SearchSettings.fromProfile(profile(Map.of("search", search)), sink::add);

        assertThat(settings.tokenization()).isEqualTo(TokenizationMode.DEFAULT);
        assertThat(settings.testDerankingFactor()).isEqualTo(0.25);
        assertThat(settings.affixSuffixes()).containsExactly("gateway");
        assertThat(settings.fieldWeights().heading()).isEqualTo(9.0);
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).details()).containsEntry("key", "pluginSettings.search.tokenization");
    }

    @Test
    void aMalformedSiblingLeavesAValidTokenizationIntact() {
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> search = new HashMap<>();
        search.put("tokenization", "identifier-aware");
        search.put("testDerankingFactor", "not a number");

        SearchSettings settings = SearchSettings.fromProfile(profile(Map.of("search", search)), sink::add);

        assertThat(settings.tokenization()).isEqualTo(TokenizationMode.IDENTIFIER_AWARE);
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).details()).containsEntry("key", "pluginSettings.search.testDerankingFactor");
    }

    /** The wire values are the on-disk stamp and the profile spelling; they must not drift. */
    @Test
    void theWireValuesAreTheExactStringsTheProfileAndTheIndexStampUse() {
        assertThat(TokenizationMode.LEGACY.wireValue()).isEqualTo("legacy");
        assertThat(TokenizationMode.IDENTIFIER_AWARE.wireValue()).isEqualTo("identifier-aware");
        assertThat(TokenizationMode.acceptedValues()).isEqualTo("legacy | identifier-aware");
        // Flipped on published evidence (see TokenizationMode.DEFAULT): Recall@5 0.248 -> 0.510
        // on the 43 SWE-bench Multilingual Java tasks.
        assertThat(TokenizationMode.DEFAULT).isEqualTo(TokenizationMode.IDENTIFIER_AWARE);
    }

    /**
     * {@code fromWireValueOrNull} returns null rather than a default, so the index-stamp path can
     * REFUSE where the profile path DIAGNOSES. An absent stamp is not {@code legacy}.
     */
    @Test
    void wireValueResolutionReturnsNullForUnknownAndNullInputRatherThanDefaulting() {
        assertThat(TokenizationMode.fromWireValueOrNull(null)).isNull();
        assertThat(TokenizationMode.fromWireValueOrNull("")).isNull();
        assertThat(TokenizationMode.fromWireValueOrNull("LEGACY")).isNull();
        assertThat(TokenizationMode.fromWireValueOrNull("legacy")).isEqualTo(TokenizationMode.LEGACY);
        assertThat(TokenizationMode.fromWireValueOrNull("identifier-aware"))
                .isEqualTo(TokenizationMode.IDENTIFIER_AWARE);
    }

    private static ProjectProfile withTokenization(Object value) {
        Map<String, Object> search = new HashMap<>();
        search.put("tokenization", value);
        return profile(Map.of("search", search));
    }

    private static ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), null);
    }
}
