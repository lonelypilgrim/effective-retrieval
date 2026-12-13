package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 351 (FR-015a / FR-016 / FR-018): the three public accessors that carry the mode across a
 * module boundary — the resolver the indexing fingerprint reads, the served-mode the response envelope
 * reports, and the issued-token view the refinement hint is built from.
 *
 * <p>All three return plain {@code String}/{@code List<String>} so {@code retrieval-core-runtime} can
 * use them without importing any {@code org.apache.lucene.*} type or this module's package-private
 * enum (Constitution I).
 */
class ServedTokenizationModeTest {

    private static ProjectProfile profile(Object tokenizationValue) {
        Map<String, Object> search = new HashMap<>();
        if (tokenizationValue != null) {
            search.put("tokenization", tokenizationValue);
        }
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of("search", search), List.of(), Map.of(), null);
    }

    /** The fingerprint input: the RESOLVED mode, as a wire string. */
    @Test
    void resolveTokenizationModeReturnsTheResolvedWireValue() {
        assertThat(LuceneArtifactSearch.resolveTokenizationMode(profile("identifier-aware")))
                .isEqualTo("identifier-aware");
        assertThat(LuceneArtifactSearch.resolveTokenizationMode(profile("legacy")))
                .isEqualTo("legacy");
        // Absent and null resolve to THE DEFAULT, not to legacy specifically.
        assertThat(LuceneArtifactSearch.resolveTokenizationMode(profile(null)))
                .isEqualTo(TokenizationMode.DEFAULT.wireValue());
        assertThat(LuceneArtifactSearch.resolveTokenizationMode(null))
                .isEqualTo(TokenizationMode.DEFAULT.wireValue());
    }

    /** A malformed value resolves to the default WITHOUT emitting a second diagnostic. */
    @Test
    void resolveTokenizationModeFallsBackOnAMalformedValueAndDoesNotThrow() {
        assertThat(LuceneArtifactSearch.resolveTokenizationMode(profile(true)))
                .isEqualTo(TokenizationMode.DEFAULT.wireValue());
        assertThat(LuceneArtifactSearch.resolveTokenizationMode(profile("identifierAware")))
                .isEqualTo(TokenizationMode.DEFAULT.wireValue());
    }

    /** With an index committed, the served mode is read from the STAMP. */
    @Test
    void servedTokenizationModeReportsTheStampOfTheCommittedIndex() {
        for (TokenizationMode mode : TokenizationMode.values()) {
            LuceneArtifactSearch search = TokenizationFixtures.searcherFor(mode);
            assertThat(search.servedTokenizationMode())
                    .as("served mode for a %s-stamped index", mode)
                    .isEqualTo(mode.wireValue());
        }
    }

    /**
     * With no index committed there is no stamp, so the configured mode is reported — the mode a
     * search WOULD run under. Reporting null there would be less informative than the truth.
     */
    @Test
    void servedTokenizationModeFallsBackToTheConfiguredModeWhenNoIndexExists() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        assertThat(search.servedTokenizationMode()).isEqualTo(TokenizationMode.DEFAULT.wireValue());

        // Configure the NON-default mode so the assertion still proves configure() is honoured
        // rather than accidentally re-asserting the default.
        search.configure(TokenizationFixtures.profileWith(TokenizationMode.LEGACY), d -> { });
        assertThat(search.servedTokenizationMode()).isEqualTo("legacy");
    }

    /** In identifier-aware mode the hint's view IS the production issued set, order included. */
    @Test
    void issuedQueryTokensReturnsTheIssuedSetInIdentifierAwareMode() {
        LuceneArtifactSearch search = TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE);

        assertThat(search.issuedQueryTokens("XMLHttpRequest"))
                .containsExactly("xmlhttprequest", "xmlhttp", "request");
        assertThat(search.issuedQueryTokens("PatientServiceImpl savePatient"))
                .containsExactly("patientserviceimpl", "patient", "service", "impl",
                        "savepatient", "save");
    }

    /**
     * <b>Legacy keeps its shipped ORDER verbatim, and that is deliberate.</b> The legacy hint has
     * always published the expander's constituents in the expander's order, while {@code matchedTokens}
     * publishes the issued set in the ISSUED order (analyzer tokens first, then the expander's
     * additions). The two name the same SET and have never agreed on order — a pre-existing defect.
     *
     * <p>Routing the legacy hint through the issued set fixes that ordering, and doing so moved a
     * committed search-envelope golden: FR-020's regression gate catching a real change to a shipped
     * payload. The gate wins. This asserts the two orders and their set-equality, so the divergence is
     * a recorded fact rather than something a later reader discovers by breaking a golden.
     */
    @Test
    void legacyPreservesItsShippedHintOrderWhichDiffersFromTheIssuedOrderButNotTheIssuedSet()
            throws java.io.IOException {
        LuceneArtifactSearch search = TokenizationFixtures.searcherFor(TokenizationMode.LEGACY);

        assertThat(search.issuedQueryTokens("PatientServiceImpl savePatient"))
                .as("the shipped hint order: expander constituents, expander order")
                .containsExactly("patientserviceimpl", "patient", "service", "impl",
                        "savepatient", "save");
        assertThat(search.issuedBm25Tokens("PatientServiceImpl savePatient"))
                .as("the issued order: analyzer tokens first, then the expander's additions")
                .containsExactly("patientserviceimpl", "savepatient", "patient", "service", "impl",
                        "save");
        assertThat(search.issuedQueryTokens("PatientServiceImpl savePatient"))
                .containsExactlyInAnyOrderElementsOf(search.issuedBm25Tokens("PatientServiceImpl savePatient"));
    }

    /** A null or blank query yields an empty list, so the hint has nothing to advertise. */
    @Test
    void issuedQueryTokensIsEmptyForNullAndBlankQueries() {
        LuceneArtifactSearch search = TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE);
        assertThat(search.issuedQueryTokens(null)).isEmpty();
        assertThat(search.issuedQueryTokens("")).isEmpty();
        assertThat(search.issuedQueryTokens("   ")).isEmpty();
    }
}
