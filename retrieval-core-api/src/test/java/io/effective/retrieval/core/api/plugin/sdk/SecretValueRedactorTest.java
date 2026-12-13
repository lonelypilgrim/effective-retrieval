package io.effective.retrieval.core.api.plugin.sdk;

import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SecretValueRedactorTest {

    @Test
    void constantsMatchFeature282Defaults() {
        assertThat(SecretValueRedactor.REDACTED).isEqualTo("[REDACTED]");
        assertThat(SecretValueRedactor.DEFAULT_MAX_VALUE_LENGTH).isEqualTo(2000);
        assertThat(SecretValueRedactor.DEFAULT_REDACT_KEY_PATTERNS).containsExactly(
                "password", "passwd", "secret", "token", "api[._-]?key", "credential");
    }

    @Test
    void resolveKeyPatternsUsesDefaultsWhenAbsent() {
        SecretValueRedactor.KeyPatternResolution resolution =
                SecretValueRedactor.resolveKeyPatterns(List.of());
        assertThat(resolution.malformed()).isFalse();
        assertThat(SecretValueRedactor.scrub("password", "x", resolution.patterns())).isEqualTo("[REDACTED]");
    }

    @Test
    void resolveKeyPatternsNonEmptyValidReplacesDefaults() {
        SecretValueRedactor.KeyPatternResolution resolution =
                SecretValueRedactor.resolveKeyPatterns(List.of("pin"));
        assertThat(resolution.malformed()).isFalse();
        assertThat(SecretValueRedactor.scrub("internal.pin", "123", resolution.patterns()))
                .isEqualTo("[REDACTED]");
        assertThat(SecretValueRedactor.scrub("password", "x", resolution.patterns())).isEqualTo("x");
    }

    @Test
    void resolveKeyPatternsEmptyOrAllInvalidRevertsToDefaults() {
        assertThat(SecretValueRedactor.resolveKeyPatterns(List.of()).malformed()).isFalse();
        SecretValueRedactor.KeyPatternResolution allBad =
                SecretValueRedactor.resolveKeyPatterns(List.of("(unclosed", "  "));
        assertThat(allBad.malformed()).isTrue();
        assertThat(SecretValueRedactor.scrub("password", "x", allBad.patterns())).isEqualTo("[REDACTED]");
    }

    @Test
    void resolveKeyPatternsSkipsUncompilableButKeepsValid() {
        SecretValueRedactor.KeyPatternResolution resolution =
                SecretValueRedactor.resolveKeyPatterns(List.of("(unclosed", "pin"));
        assertThat(resolution.malformed()).isTrue();
        assertThat(SecretValueRedactor.scrub("pin", "123", resolution.patterns())).isEqualTo("[REDACTED]");
    }

    @Test
    void scrubRedactsOnKeyMatchElseTruncatesTo2000() {
        List<Pattern> defaults = SecretValueRedactor.resolveKeyPatterns(List.of()).patterns();
        assertThat(SecretValueRedactor.scrub("db.password", "s3cr3t", defaults)).isEqualTo("[REDACTED]");
        String twoThousand = "x".repeat(2000);
        String twoThousandOne = "x".repeat(2001);
        assertThat(SecretValueRedactor.scrub("notes", twoThousand, defaults)).hasSize(2000);
        assertThat(SecretValueRedactor.scrub("notes", twoThousandOne, defaults)).hasSize(2000);
    }

    // Feature 470 (T010): the additive key predicate and the max-length overload.

    @Test
    void isRedactedKeyAgreesWithScrubForDefaultAndConfiguredPatterns() {
        List<Pattern> defaults = SecretValueRedactor.resolveKeyPatterns(null).patterns();
        List<Pattern> pinOnly = SecretValueRedactor.resolveKeyPatterns(List.of("pin")).patterns();
        for (List<Pattern> patterns : List.of(defaults, pinOnly)) {
            for (String key : List.of("password", "DB_PASSWD", "clientSecret", "authToken", "api_key", "apiKey",
                    "api.key", "credentials", "internal.pin", "username", "notes", "Authorization")) {
                boolean redacted = SecretValueRedactor.REDACTED.equals(SecretValueRedactor.scrub(key, "v", patterns));
                assertThat(SecretValueRedactor.isRedactedKey(key, patterns)).as(key).isEqualTo(redacted);
            }
        }
        assertThat(SecretValueRedactor.isRedactedKey("clientSecret", defaults)).isTrue();
        assertThat(SecretValueRedactor.isRedactedKey("Authorization", defaults)).isFalse();
        assertThat(SecretValueRedactor.isRedactedKey("password", pinOnly)).isFalse();
    }

    @Test
    void isRedactedKeyTreatsNullOrEmptyPatternsAsDefaultsAndANullKeyAsNoMatch() {
        assertThat(SecretValueRedactor.isRedactedKey("password", null)).isTrue();
        assertThat(SecretValueRedactor.isRedactedKey("password", List.of())).isTrue();
        assertThat(SecretValueRedactor.isRedactedKey(null, null)).isFalse();
        assertThat(SecretValueRedactor.isRedactedKey("", null)).isFalse();
    }

    @Test
    void anEmptyKeyIsStillTestedAgainstThePatternsAsTheThreeArgumentScrubAlwaysDid() {
        // Opus diff r1: an operator pattern ".*" redacted the properties line "=s3cret" (key "") before 470;
        // isRedactedKey must not short-circuit the empty key to "no match".
        List<Pattern> everything = List.of(Pattern.compile(".*"));
        assertThat(SecretValueRedactor.isRedactedKey("", everything)).isTrue();
        assertThat(SecretValueRedactor.scrub("", "s3cret", everything)).isEqualTo(SecretValueRedactor.REDACTED);
        assertThat(SecretValueRedactor.scrub("", "s3cret", everything, 10)).isEqualTo(SecretValueRedactor.REDACTED);
        assertThat(SecretValueRedactor.scrub("", "s3cret", null)).isEqualTo("s3cret");
    }

    @Test
    void scrubWithMaxLengthCutsExactlyAtTheGivenBoundary() {
        List<Pattern> defaults = SecretValueRedactor.resolveKeyPatterns(null).patterns();
        assertThat(SecretValueRedactor.scrub("notes", "y".repeat(16_383), defaults, 16_384)).hasSize(16_383);
        assertThat(SecretValueRedactor.scrub("notes", "y".repeat(16_384), defaults, 16_384)).hasSize(16_384);
        String cut = SecretValueRedactor.scrub("notes", "a".repeat(16_384) + "TAIL", defaults, 16_384);
        assertThat(cut).hasSize(16_384).doesNotContain("T");
        assertThat(SecretValueRedactor.scrub("db.password", "z".repeat(20_000), defaults, 16_384))
                .isEqualTo(SecretValueRedactor.REDACTED);
        assertThat(SecretValueRedactor.scrub("notes", "", defaults, 16_384)).isEmpty();
        assertThat(SecretValueRedactor.scrub("notes", null, defaults, 16_384)).isEmpty();
    }

    @Test
    void theThreeArgumentScrubStaysTheTwoThousandCapForPropertiesAndXmlFallback() {
        List<Pattern> defaults = SecretValueRedactor.resolveKeyPatterns(null).patterns();
        String long3000 = "q".repeat(3000);
        assertThat(SecretValueRedactor.scrub("notes", long3000, defaults))
                .isEqualTo(SecretValueRedactor.scrub("notes", long3000, defaults, SecretValueRedactor.DEFAULT_MAX_VALUE_LENGTH))
                .hasSize(2000);
    }
}
