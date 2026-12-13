package io.effective.retrieval.core.runtime.negative;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T009/SC-007 + O2-glob) — {@link NegativeConstraintsConfig#fromProfile}: absent→defaults;
 * disable-rule; downgrade-to-advisory; unknown-rule→warning (no failure); malformed-block→warning;
 * malformed/empty glob→{@code malformed_glob}+dropped; >64 globs→{@code too_many_globs}+capped. Never throws.
 */
class NegativeConstraintsConfigTest {

    @Test
    void absentSettingsYieldDefaultsAllRulesOn() {
        List<String> sink = new ArrayList<>();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(null, sink::add);
        assertThat(sink).isEmpty();
        for (String code : NegativeConstraintCodes.RULE_CODES) {
            assertThat(config.isDisabled(code)).isFalse();
            assertThat(config.isDowngraded(code)).isFalse();
        }
        assertThat(config.generatedPathGlobs()).isEmpty();
    }

    @Test
    void absentNegativeConstraintsBlockYieldsDefaults() {
        List<String> sink = new ArrayList<>();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("changeRisk", Map.of()), sink::add);
        assertThat(sink).isEmpty();
        assertThat(config).isSameAs(NegativeConstraintsConfig.DEFAULT);
    }

    @Test
    void disableRuleSuppressesThatCodeOnly() {
        List<String> sink = new ArrayList<>();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("disabledRules",
                        List.of(NegativeConstraintCodes.DO_NOT_RENAME))), sink::add);
        assertThat(sink).isEmpty();
        assertThat(config.isDisabled(NegativeConstraintCodes.DO_NOT_RENAME)).isTrue();
        assertThat(config.isDisabled(NegativeConstraintCodes.DO_NOT_MOVE_CLASS)).isFalse();
    }

    @Test
    void downgradeToAdvisoryMarksThatCode() {
        List<String> sink = new ArrayList<>();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("downgradeToAdvisory",
                        List.of(NegativeConstraintCodes.DO_NOT_MOVE_CLASS))), sink::add);
        assertThat(sink).isEmpty();
        assertThat(config.isDowngraded(NegativeConstraintCodes.DO_NOT_MOVE_CLASS)).isTrue();
        assertThat(config.isDowngraded(NegativeConstraintCodes.DO_NOT_RENAME)).isFalse();
    }

    @Test
    void unknownRuleCodeYieldsWarningButKeepsKnownCodesAndDoesNotFail() {
        List<String> sink = new ArrayList<>();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("disabledRules",
                        List.of("negative.bogus_rule", NegativeConstraintCodes.DO_NOT_RENAME))), sink::add);
        assertThat(sink).containsExactly(NegativeConstraintCodes.CONFIG_UNKNOWN_RULE);
        assertThat(config.isDisabled(NegativeConstraintCodes.DO_NOT_RENAME)).isTrue();
    }

    @Test
    void malformedBlockYieldsWarningAndDefaults() {
        List<String> sink = new ArrayList<>();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", "not-a-map"), sink::add);
        assertThat(sink).containsExactly(NegativeConstraintCodes.CONFIG_MALFORMED_SETTINGS);
        assertThat(config).isSameAs(NegativeConstraintsConfig.DEFAULT);
    }

    @Test
    void malformedListShapeYieldsMalformedSettings() {
        List<String> sink = new ArrayList<>();
        NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("disabledRules", "not-a-list")), sink::add);
        assertThat(sink).containsExactly(NegativeConstraintCodes.CONFIG_MALFORMED_SETTINGS);
    }

    @Test
    void malformedOrEmptyGlobIsDroppedWithWarning() {
        List<String> sink = new ArrayList<>();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("generatedPathGlobs",
                        new ArrayList<>(java.util.Arrays.asList("**/generated/**", "  ", "[", null)))),
                sink::add);
        assertThat(config.generatedPathGlobs()).containsExactly("**/generated/**");
        assertThat(sink).contains(NegativeConstraintCodes.CONFIG_MALFORMED_GLOB);
    }

    @Test
    void tooManyGlobsAreCappedWithWarning() {
        List<String> globs = new ArrayList<>();
        for (int i = 0; i < NegativeConstraintsConfig.MAX_GLOBS + 5; i++) {
            globs.add("**/gen" + i + "/**");
        }
        List<String> sink = new ArrayList<>();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("generatedPathGlobs", globs)), sink::add);
        assertThat(config.generatedPathGlobs()).hasSize(NegativeConstraintsConfig.MAX_GLOBS);
        assertThat(sink).contains(NegativeConstraintCodes.CONFIG_TOO_MANY_GLOBS);
    }

    @Test
    void neverThrowsOnDegenerateInput() {
        org.assertj.core.api.Assertions.assertThatCode(() -> {
            NegativeConstraintsConfig.fromProfile(Map.of("negativeConstraints",
                    Map.of("disabledRules", List.of(1, 2, 3), "generatedPathGlobs", List.of(42))), null);
        }).doesNotThrowAnyException();
    }

    @Test
    void multipleUnknownRuleCodesEmitASingleUnknownWarning() {
        // a list with several unknown codes collapses to ONE unknown_rule warning (not one per code).
        List<String> sink = new ArrayList<>();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("downgradeToAdvisory",
                        List.of("a.b", "c.d", NegativeConstraintCodes.DO_NOT_MOVE_CLASS))), sink::add);
        assertThat(sink).containsExactly(NegativeConstraintCodes.CONFIG_UNKNOWN_RULE);
        assertThat(config.isDowngraded(NegativeConstraintCodes.DO_NOT_MOVE_CLASS)).isTrue();
    }

    @Test
    void numericRuleCodeEntriesAreTreatedAsUnknown() {
        List<String> sink = new ArrayList<>();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("disabledRules", List.of(123, 456))), sink::add);
        assertThat(sink).containsExactly(NegativeConstraintCodes.CONFIG_UNKNOWN_RULE);
        for (String code : NegativeConstraintCodes.RULE_CODES) {
            assertThat(config.isDisabled(code)).isFalse();
        }
    }

    @Test
    void blankRuleCodeEntriesEmitMalformedSettingsAndAreDropped() {
        List<String> sink = new ArrayList<>();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("disabledRules",
                        new ArrayList<>(java.util.Arrays.asList("  ", NegativeConstraintCodes.DO_NOT_RENAME)))),
                sink::add);
        assertThat(sink).contains(NegativeConstraintCodes.CONFIG_MALFORMED_SETTINGS);
        assertThat(config.isDisabled(NegativeConstraintCodes.DO_NOT_RENAME)).isTrue();
    }

    @Test
    void validGlobsAreRetainedInInsertionOrder() {
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("generatedPathGlobs",
                        List.of("**/generated/**", "build/**", "**/*.g.java"))), null);
        assertThat(config.generatedPathGlobs())
                .containsExactly("**/generated/**", "build/**", "**/*.g.java");
    }

    @Test
    void exactlySixtyFourGlobsAreAllRetainedWithNoOverflowWarning() {
        List<String> globs = new ArrayList<>();
        for (int i = 0; i < NegativeConstraintsConfig.MAX_GLOBS; i++) {
            globs.add("**/gen" + i + "/**");
        }
        List<String> sink = new ArrayList<>();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("generatedPathGlobs", globs)), sink::add);
        assertThat(config.generatedPathGlobs()).hasSize(NegativeConstraintsConfig.MAX_GLOBS);
        assertThat(sink).doesNotContain(NegativeConstraintCodes.CONFIG_TOO_MANY_GLOBS);
    }
}
