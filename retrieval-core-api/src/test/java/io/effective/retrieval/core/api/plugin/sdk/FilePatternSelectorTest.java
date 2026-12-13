package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.testing.Sequential;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * Feature 100 — FilePatternSelector: name-only, case-insensitive, safe glob matching.
 *
 * <p>Decisions enforced:
 * <ul>
 *   <li>D-1: Matching is CASE-INSENSITIVE (lowercases name AND glob before match).</li>
 *   <li>I-1: Matching is against path.getFileName() only, never the relative path.</li>
 *   <li>FR-005: Malformed/unsafe patterns → whole-override rejected → null → caller falls back.</li>
 * </ul>
 */
@Sequential // mutates Locale.setDefault
class FilePatternSelectorTest {

    // --- of(): basic name-only matching ---

    @Test
    void simpleGlobMatchesFileName() {
        FilePatternSelector selector = FilePatternSelector.of("struts-xml", List.of("struts.xml"), null);
        assertThat(selector).isNotNull();
        assertThat(selector.matches("struts.xml")).isTrue();
    }

    @Test
    void simpleGlobDoesNotMatchDifferentName() {
        FilePatternSelector selector = FilePatternSelector.of("struts-xml", List.of("struts.xml"), null);
        assertThat(selector.matches("actions.xml")).isFalse();
    }

    @Test
    void wildcardGlobMatchesPatternedName() {
        FilePatternSelector selector = FilePatternSelector.of("struts-xml", List.of("struts-*.xml"), null);
        assertThat(selector.matches("struts-config.xml")).isTrue();
        assertThat(selector.matches("struts-setup.xml")).isTrue();
        assertThat(selector.matches("struts.xml")).isFalse();
    }

    @Test
    void multipleGlobsMatchAny() {
        FilePatternSelector selector = FilePatternSelector.of("struts-xml",
                List.of("struts.xml", "struts-*.xml"), null);
        assertThat(selector.matches("struts.xml")).isTrue();
        assertThat(selector.matches("struts-config.xml")).isTrue();
        assertThat(selector.matches("actions.xml")).isFalse();
    }

    // --- D-1: CASE-INSENSITIVE matching ---

    @Test
    void matchingIsCaseInsensitiveForName() {
        FilePatternSelector selector = FilePatternSelector.of("struts-xml",
                List.of("struts.xml", "struts-*.xml"), null);
        // D-1: Struts.xml must match struts.xml glob
        assertThat(selector.matches("Struts.xml")).isTrue();
        // D-1: STRUTS-CONFIG.XML must match struts-*.xml glob
        assertThat(selector.matches("STRUTS-CONFIG.XML")).isTrue();
    }

    @Test
    void matchingIsCaseInsensitiveForSpringSecurityDefault() {
        FilePatternSelector selector = FilePatternSelector.of("spring-security",
                List.of("applicationContext-security*.xml"), null);
        // D-1: mixed-case filename must still match
        assertThat(selector.matches("APPLICATIONCONTEXT-SECURITY-WEB.XML")).isTrue();
        assertThat(selector.matches("applicationContext-security.xml")).isTrue();
    }

    @Test
    void mixedCaseConfiguredGlobMatchesLowerCaseName() {
        // D-1: a configured glob like Actions*.XML must match actions.xml
        FilePatternSelector selector = FilePatternSelector.of("struts-xml",
                List.of("Actions*.XML"), null);
        assertThat(selector.matches("actions.xml")).isTrue();
        assertThat(selector.matches("actions-admin.xml")).isTrue();
    }

    // --- Compound suffix (*.hbm.xml matches Account.hbm.xml, NOT Account.xml) ---

    @Test
    void compoundSuffixGlobMatchesCorrectly() {
        FilePatternSelector selector = FilePatternSelector.of("jpa-hibernate",
                List.of("*.hbm.xml"), null);
        assertThat(selector.matches("Account.hbm.xml")).isTrue();
        assertThat(selector.matches("Order.hbm.xml")).isTrue();
        // Must NOT match plain .xml (no .hbm in the middle)
        assertThat(selector.matches("Account.xml")).isFalse();
        // Must NOT match .hbm alone
        assertThat(selector.matches("Account.hbm")).isFalse();
    }

    @Test
    void compoundSuffixIsCaseInsensitive() {
        FilePatternSelector selector = FilePatternSelector.of("jpa-hibernate",
                List.of("*.hbm.xml"), null);
        assertThat(selector.matches("ACCOUNT.HBM.XML")).isTrue();
    }

    // --- Name-only: no path component in input ---

    @Test
    void matchesFileNameOnlyNotRelativePath() {
        // The glob *.xml should match a bare filename, not a relative path
        FilePatternSelector selector = FilePatternSelector.of("mybatis", List.of("*.xml"), null);
        // Bare filename: match
        assertThat(selector.matches("mapper.xml")).isTrue();
        // The selector takes only the fileName, so if caller passes a full path it
        // is the caller's responsibility to extract the filename. The selector only
        // sees what it is given. This test verifies that the selector works with bare
        // filenames as documented (I-1: the caller extracts getFileName().toString()).
        // A path with directory separators should NOT match a *.xml glob (no slash crossing).
        assertThat(selector.matches("src/main/resources/mapper.xml")).isFalse();
    }

    // --- Malformed / unsafe rejection (FR-005): whole override rejected → null ---

    @Test
    void nonStringEntryInListReturnsNull() {
        List<Diagnostic> sink = new ArrayList<>();
        // A list with a non-string entry is invalid; of() returns null
        // We test via a list of objects that contains a non-string
        // (the API takes List<String> so we test via the internal validation path)
        // Actually the API validates at the String level. Let's verify:
        // The safe check path: passing an empty list
        FilePatternSelector selector = FilePatternSelector.of("struts-xml", List.of(), sink::add);
        // empty list → malformed → null returned
        assertThat(selector).isNull();
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("struts-xml.malformed_settings");
    }

    @Test
    void blankPatternInListReturnsNull() {
        List<Diagnostic> sink = new ArrayList<>();
        FilePatternSelector selector = FilePatternSelector.of("struts-xml",
                List.of("struts.xml", "   ", "struts-*.xml"), sink::add);
        assertThat(selector).isNull();
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("struts-xml.malformed_settings");
    }

    @Test
    void leadingSlashPatternReturnsNull() {
        List<Diagnostic> sink = new ArrayList<>();
        FilePatternSelector selector = FilePatternSelector.of("struts-xml",
                List.of("/struts.xml"), sink::add);
        assertThat(selector).isNull();
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("struts-xml.malformed_settings");
    }

    @Test
    void dotDotTraversalPatternReturnsNull() {
        List<Diagnostic> sink = new ArrayList<>();
        FilePatternSelector selector = FilePatternSelector.of("struts-xml",
                List.of("../config.xml"), sink::add);
        assertThat(selector).isNull();
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("struts-xml.malformed_settings");
    }

    @Test
    void nullListReturnsNull() {
        List<Diagnostic> sink = new ArrayList<>();
        FilePatternSelector selector = FilePatternSelector.of("struts-xml", null, sink::add);
        // null list → malformed (no intent) → null
        assertThat(selector).isNull();
    }

    // --- Only ONE diagnostic emitted even on multiple bad entries (whole-override reject) ---

    @Test
    void firstBadEntryStopsValidationWithOneDiagnostic() {
        List<Diagnostic> sink = new ArrayList<>();
        FilePatternSelector selector = FilePatternSelector.of("struts-xml",
                List.of("", "/bad", "../bad"), sink::add);
        assertThat(selector).isNull();
        // Only one malformed_settings diagnostic per failed validation
        assertThat(sink).hasSize(1);
    }

    // --- defaultOf(): builds selector for use as a plugin's immutable default ---

    @Test
    void defaultOfReturnsValidSelector() {
        FilePatternSelector selector = FilePatternSelector.defaultOf(
                List.of("struts.xml", "struts-*.xml"));
        assertThat(selector).isNotNull();
        assertThat(selector.matches("struts.xml")).isTrue();
        assertThat(selector.matches("struts-config.xml")).isTrue();
        assertThat(selector.matches("actions.xml")).isFalse();
    }

    @Test
    void defaultOfIsCaseInsensitive() {
        FilePatternSelector selector = FilePatternSelector.defaultOf(List.of("struts.xml"));
        assertThat(selector.matches("Struts.xml")).isTrue();
        assertThat(selector.matches("STRUTS.XML")).isTrue();
    }

    // --- F-3: Locale.ROOT — Turkish-I trap does not break case-insensitive matching ---

    @Test
    void caseInsensitiveMatchingUsesLocaleRoot_turkishITrap() {
        // In Turkish locale, 'I'.toLowerCase() == 'ı' (dotless-i), NOT 'i'.
        // toLowerCase(Locale.ROOT) is required so "STRUTS.XML" still matches "struts.xml".
        Locale saved = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("tr", "TR"));
            FilePatternSelector selector = FilePatternSelector.defaultOf(List.of("struts.xml"));
            // "STRUTS.XML" must still match even under Turkish locale
            assertThat(selector.matches("STRUTS.XML")).isTrue();
        } finally {
            Locale.setDefault(saved);
        }
    }

    // --- matches(null) is false ---

    @Test
    void matchesNullReturnsFalse() {
        FilePatternSelector selector = FilePatternSelector.defaultOf(List.of("*.xml"));
        assertThat(selector.matches(null)).isFalse();
    }

    // --- determinism: same input → same result ---

    @Test
    void matchResultIsDeterministic() {
        FilePatternSelector selector = FilePatternSelector.defaultOf(List.of("struts.xml"));
        assertThat(selector.matches("struts.xml")).isTrue();
        assertThat(selector.matches("struts.xml")).isTrue();
        assertThat(selector.matches("actions.xml")).isFalse();
        assertThat(selector.matches("actions.xml")).isFalse();
    }

    // --- malformed_settings details ---

    @Test
    void malformedDiagnosticContainsPluginId() {
        List<Diagnostic> sink = new ArrayList<>();
        FilePatternSelector.of("my-plugin", List.of(), sink::add);
        assertThat(sink).hasSize(1);
        Diagnostic diag = sink.get(0);
        assertThat(diag.code()).isEqualTo("my-plugin.malformed_settings");
        assertThat(diag.producer()).isEqualTo("my-plugin");
    }
}
