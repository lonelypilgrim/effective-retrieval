package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 351 (FR-014, T033): the index-side chain and the query-side expander are mutually
 * exclusive. Running both double-expands and inflates {@code matchedTokens} with a vocabulary only
 * one of them produced.
 *
 * <p><b>The fixture choice is the whole test.</b> On seven of ten probed identifiers the expander's
 * output is a SUBSET of the chain's — {@code findByUserId}, {@code ContainerSearchService},
 * {@code com.example.Foo}, {@code TRANSFER_EXECUTE}, {@code transfer.execution.enabled},
 * {@code Apg42Result} and {@code container search} all produce the identical token set either way.
 * An exclusivity test written on any of those passes whether or not the expander is also unioned in,
 * because unioning it changes no term. Measured, not assumed: {@code research.md} §9.
 *
 * <p>Only three inputs discriminate, and they do so through three different mechanisms. They are the
 * only ones used here, and the forbidden seven are pinned below so a future edit cannot quietly
 * substitute a comfortable fixture for a discriminating one.
 */
class Bm25ExpanderExclusivityTest {

    private static LuceneArtifactSearch mode(TokenizationMode mode) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(TokenizationFixtures.profileWith(mode), d -> { });
        return search;
    }

    /**
     * Discriminator 1 — an acronym run. The expander's {@code splitCamel} breaks {@code XMLHttpRequest}
     * at the upper-to-upper-lower transition and yields {@code xml} + {@code http};
     * {@code WordDelimiterGraphFilter} does not, yielding {@code xmlhttp}. So {@code xml} and
     * {@code http} appear if and only if the expander ran.
     */
    @Test
    void anAcronymRunExposesExpanderOnlyTokensWhenTheExpanderIsWronglyUnioned() throws IOException {
        assertThat(mode(TokenizationMode.IDENTIFIER_AWARE).issuedBm25Tokens("XMLHttpRequest"))
                .containsExactly("xmlhttprequest", "xmlhttp", "request")
                .doesNotContain("xml", "http");

        assertThat(mode(TokenizationMode.LEGACY).issuedBm25Tokens("XMLHttpRequest"))
                .contains("xml", "http");
    }

    /**
     * Discriminator 2 — a separator {@code StandardTokenizer} consumes before the delimiter filter
     * ever sees the token. The chain therefore never has the undivided form to preserve, while the
     * expander lowercases the raw word and keeps it. {@code kebab-case-name} appears iff the expander ran.
     */
    @Test
    void aTokenizerConsumedSeparatorExposesTheExpandersUndividedForm() throws IOException {
        assertThat(mode(TokenizationMode.IDENTIFIER_AWARE).issuedBm25Tokens("kebab-case-name"))
                .containsExactly("kebab", "case", "name")
                .doesNotContain("kebab-case-name");

        assertThat(mode(TokenizationMode.LEGACY).issuedBm25Tokens("kebab-case-name"))
                .contains("kebab-case-name");
    }

    /** Discriminator 3 — the same mechanism via {@code $}. */
    @Test
    void aDollarSeparatedNestedTypeExposesTheExpandersUndividedForm() throws IOException {
        assertThat(mode(TokenizationMode.IDENTIFIER_AWARE).issuedBm25Tokens("Outer$Inner"))
                .containsExactly("outer", "inner")
                .doesNotContain("outer$inner");

        assertThat(mode(TokenizationMode.LEGACY).issuedBm25Tokens("Outer$Inner"))
                .contains("outer$inner");
    }

    /**
     * The legacy arm is unchanged from feature 052: the stock analyzer tokens unioned with the
     * expander's constituents, in that order. Asserted exactly, because "identifier-aware does not
     * expand" is only half of FR-014.
     */
    @Test
    void theLegacyArmStillUnionsTheExpanderExactlyAsFeature052Shipped() throws IOException {
        assertThat(mode(TokenizationMode.LEGACY).issuedBm25Tokens("findByUserId"))
                .containsExactly("findbyuserid", "find", "by", "user", "id");
        assertThat(mode(TokenizationMode.LEGACY).issuedBm25Tokens("XMLHttpRequest"))
                .containsExactly("xmlhttprequest", "xml", "http", "request");
    }

    /**
     * <b>The guard on the guard.</b> These seven inputs produce identical token sets under both arms,
     * so an exclusivity assertion written on any of them is vacuous. Pinning that fact here means a
     * later edit that "simplifies" the three discriminators above into one of these fails a test
     * instead of silently disarming FR-014.
     */
    @Test
    void theSevenNonDiscriminatingInputsProduceIdenticalTokensUnderBothArmsAndMustNotBeUsedAsProbes()
            throws IOException {
        LuceneArtifactSearch legacy = mode(TokenizationMode.LEGACY);
        LuceneArtifactSearch aware = mode(TokenizationMode.IDENTIFIER_AWARE);

        for (String input : List.of("findByUserId", "ContainerSearchService", "com.example.Foo",
                "TRANSFER_EXECUTE", "transfer.execution.enabled", "Apg42Result", "container search")) {
            assertThat(aware.issuedBm25Tokens(input))
                    .as("'%s' cannot discriminate FR-014: both arms agree, so it must never be a probe",
                            input)
                    .isEqualTo(legacy.issuedBm25Tokens(input));
        }
    }

    /** FR-007: one-character constituents are dropped on both arms, as they were before this feature. */
    @Test
    void oneCharacterConstituentsAreDroppedOnBothArms() throws IOException {
        assertThat(mode(TokenizationMode.IDENTIFIER_AWARE).issuedBm25Tokens("aValue"))
                .containsExactly("avalue", "value")
                .doesNotContain("a");
        assertThat(mode(TokenizationMode.LEGACY).issuedBm25Tokens("aValue"))
                .containsExactly("avalue", "value")
                .doesNotContain("a");
    }

    /** A blank query issues nothing under either arm — the boundary that would otherwise NPE or over-match. */
    @Test
    void blankQueriesIssueNoTokensUnderEitherArm() throws IOException {
        for (TokenizationMode m : TokenizationMode.values()) {
            assertThat(mode(m).issuedBm25Tokens("")).isEmpty();
            assertThat(mode(m).issuedBm25Tokens("   ")).isEmpty();
        }
    }
}
