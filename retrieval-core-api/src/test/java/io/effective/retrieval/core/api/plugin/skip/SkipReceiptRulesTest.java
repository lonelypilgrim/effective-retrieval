package io.effective.retrieval.core.api.plugin.skip;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Feature 533 (T014, D5 as amended by T004(e)). The expected column was checked case by case against the
 * independent table in {@code specs/533-honest-degradation/measurement/classify533.py}.
 */
class SkipReceiptRulesTest {

    private static Optional<SkipCategory> of(String code) {
        return SkipReceiptRules.classify(code, Map.of());
    }

    private static Optional<SkipCategory> withReason(String code, Object reason) {
        Map<String, Object> details = new HashMap<>();
        details.put(SkipReceiptRules.SKIP_REASON, reason);
        return SkipReceiptRules.classify(code, details);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "a.file_too_large, TOO_LARGE",
            "a.parse_failure, PARSE_FAILED",
            "a.parse_failed, PARSE_FAILED",
            "a.parse_error, PARSE_FAILED",
            "a.read_failure, UNREADABLE",
            "a.read_failed, UNREADABLE",
            "a.xml_parse_failure, PARSE_FAILED",
            "a.FILE-TOO-LARGE, TOO_LARGE"})
    void everySuffixRow(String code, SkipCategory expected) {
        assertThat(of(code)).contains(expected);
    }

    @ParameterizedTest(name = "skipReason {0} -> {1}")
    @CsvSource({
            "too_large, TOO_LARGE",
            "parse_failure, PARSE_FAILED",
            "parse_failed, PARSE_FAILED",
            "unreadable, UNREADABLE",
            "a_reason_nobody_declared, OTHER",
            "TOO_LARGE, OTHER"})
    void everySkipReasonValue(String reason, SkipCategory expected) {
        assertThat(withReason("x.anything", reason)).contains(expected);
    }

    @Test
    void skipReasonBeatsTheSuffix() {
        assertThat(withReason("java.parse_failure", "unreadable")).contains(SkipCategory.UNREADABLE);
        assertThat(withReason("entrypoint.profile.parse_error", "too_large")).contains(SkipCategory.TOO_LARGE);
    }

    @Test
    void aNonStringSkipReasonIsIgnoredAndTheSuffixDecides() {
        assertThat(withReason("java.parse_failure", 7)).contains(SkipCategory.PARSE_FAILED);
        assertThat(withReason("properties.malformed", null)).isEmpty();
    }

    @Test
    void theParseCapCodeIsASkipAndItsSummaryIsNot() {
        assertThat(of("java.parse.file-too-large")).contains(SkipCategory.TOO_LARGE);
        assertThat(of("java.parse.file-too-large.summary")).isEmpty();
        assertThat(of("java-parse.file_too_large_summary")).isEmpty();
    }

    @Test
    void dottedAndHyphenatedLocalNamesNormalise() {
        assertThat(of("jaxrs.file.too_large")).contains(SkipCategory.TOO_LARGE);
        assertThat(of("xml-fallback.parse_error")).contains(SkipCategory.PARSE_FAILED);
        assertThat(of("properties.malformed")).isEmpty();
    }

    @Test
    void queryTimeAndRunLevelCodesAreNotSkips() {
        for (String code : new String[] {"fragment.unreadable", "index.child_result_unreadable",
                "link-census.manifest_unreadable", "index.input_unreadable", "java.parse.asm.skipped",
                "java.parse.call.bytecode-skipped", "index.unsafe_plugin_reextraction_skipped",
                "index.generated_dir_skipped", "profile.source_root_skipped", "retrieval.query_too_large"}) {
            assertThat(of(code)).as(code).isEmpty();
        }
    }

    @Test
    void nullInputsAreNotSkips() {
        assertThat(SkipReceiptRules.classify(null)).isEmpty();
        assertThat(SkipReceiptRules.classify(null, null)).isEmpty();
        assertThat(SkipReceiptRules.classify("java.parse_failure", null)).contains(SkipCategory.PARSE_FAILED);
    }

    /** Every skip-shaped code the T004(e) sweep found, and its category under the amended rule. */
    @Test
    void everyCodeTheEmissionSweepFoundClassifiesAsExpected() {
        Map<String, SkipCategory> sweep = new LinkedHashMap<>();
        sweep.put("java.parse.file-too-large", SkipCategory.TOO_LARGE);
        sweep.put("jaxrs.file.too_large", SkipCategory.TOO_LARGE);
        for (String prefix : new String[] {"struts-xml", "spring-security", "javascript", "freemarker", "javadoc",
                "markdown", "springdata", "web-xml", "xml-fallback"}) {
            sweep.put(prefix + ".file_too_large", SkipCategory.TOO_LARGE);
        }
        for (String prefix : new String[] {"java", "spring", "struts-xml", "spring-security", "javascript",
                "freemarker", "javadoc", "liquibase", "springdata", "web-xml", "sql", "io"}) {
            sweep.put(prefix + ".parse_failure", SkipCategory.PARSE_FAILED);
        }
        for (String code : new String[] {"mybatis.xml_parse_failure", "ofbiz.entity.xml_parse_failure",
                "ofbiz.testdef.xml_parse_failure", "jpa.parse_failed", "tests.parse_failed", "maven.pom_parse_failed",
                "xml-fallback.parse_error", "entrypoint.profile.parse_error"}) {
            sweep.put(code, SkipCategory.PARSE_FAILED);
        }
        for (String code : new String[] {"java.read_failure", "spring.read_failure", "io.read_failure",
                "jpa.read_failed"}) {
            sweep.put(code, SkipCategory.UNREADABLE);
        }
        sweep.forEach((code, expected) -> assertThat(of(code)).as(code).contains(expected));
        // T004(e): 31 codes the sweep found by the planned suffixes, plus the 4 the planned rule missed.
        assertThat(sweep).hasSize(35);
    }

    @Test
    void wireSpellings() {
        assertThat(SkipCategory.TOO_LARGE.wire()).isEqualTo("too_large");
        assertThat(SkipCategory.PARSE_FAILED.wire()).isEqualTo("parse_failed");
        assertThat(SkipCategory.UNREADABLE.wire()).isEqualTo("unreadable");
        assertThat(SkipCategory.OTHER.wire()).isEqualTo("other");
    }
}
