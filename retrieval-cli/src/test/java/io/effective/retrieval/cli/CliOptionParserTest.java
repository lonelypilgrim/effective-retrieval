package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import org.junit.jupiter.api.Test;

/** Token boundaries that real dispatch matrices cannot isolate from typed-value validation. */
class CliOptionParserTest {
    @Test
    void aMisspelledInternalDomainIsAnImplementationFaultEvenWithNoArguments() {
        assertThatIllegalStateException().isThrownBy(() -> CliOptionParser.parse("seach", new String[0]))
                .withMessage("Unknown CLI option domain: seach");
    }

    @Test
    void anUnknownOptionWithoutAValueIsStillAnUnknownOption() {
        assertThatIllegalArgumentException().isThrownBy(() -> parse("search", "--typo"))
                .withMessage("Unknown option: --typo (command: search)");
    }

    @Test
    void aValueTakingOptionMustNotConsumeTheNextOption() {
        assertThatIllegalArgumentException().isThrownBy(() -> parse("search", "--max-results"))
                .withMessage("Missing value for --max-results");
        assertThatIllegalArgumentException().isThrownBy(() -> parse("search", "--max-results", "--format", "json"))
                .withMessage("Missing value for --max-results");
    }

    @Test
    void ordinaryBooleanFlagsKeepTheirExistingValuelessArity() {
        var parsed = parse("index", "--force", "--format", "plain");
        assertThat(parsed).containsExactly(
                org.assertj.core.api.Assertions.entry("--force", "true"),
                org.assertj.core.api.Assertions.entry("--format", "plain"));
        assertThatIllegalArgumentException().isThrownBy(() -> parse("index", "--force", "true"))
                .withMessage("Unexpected argument: true");
    }

    @Test
    void typedValuesAndEmptyValuesArePreservedForTheExistingConsumers() {
        var parsed = parse("search", "--max-results", "-1", "--module", "", "--cursor", "  token  ");
        assertThat(parsed).containsExactly(
                org.assertj.core.api.Assertions.entry("--max-results", "-1"),
                org.assertj.core.api.Assertions.entry("--module", ""),
                org.assertj.core.api.Assertions.entry("--cursor", "  token  "));
    }

    @Test
    void duplicateValuesKeepTheLastValueAndOriginalInsertionOrder() {
        var parsed = parse("search", "--max-results", "3", "--format", "json", "--max-results", "7");
        assertThat(parsed).containsExactly(
                org.assertj.core.api.Assertions.entry("--max-results", "7"),
                org.assertj.core.api.Assertions.entry("--format", "json"));
    }

    @Test
    void aMisplacedClaimSelectorDoesNotHideTheEarlierMissingValue() {
        assertThatIllegalArgumentException().isThrownBy(() -> parse("check-facts", "--subject", "--claims", "f.json"))
                .withMessage("Missing value for --subject");
    }

    @Test
    void newEqualsOrDelimiterSyntaxIsNotInventedByDomainValidation() {
        assertThatIllegalArgumentException().isThrownBy(() -> parse("search", "--max-results=7"))
                .withMessage("Unknown option: --max-results=7 (command: search)");
        assertThatIllegalArgumentException().isThrownBy(() -> parse("search", "--"))
                .withMessage("Unknown option: -- (command: search)");
        assertThatIllegalArgumentException().isThrownBy(() -> parse("search", "orphan"))
                .withMessage("Unexpected argument: orphan");
    }

    private static java.util.Map<String, String> parse(String domain, String... args) {
        return CliOptionParser.parse(domain, args);
    }
}
