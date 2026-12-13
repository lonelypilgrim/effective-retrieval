package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 351 (FR-018, T061): the {@code search.query_expanded} hint reports the tokens the search
 * path ISSUED.
 *
 * <p><b>This test drives the production path on purpose.</b> Before 351 the hint called
 * {@code CamelCaseTokenExpander.expandQuery} a second time, here in {@code retrieval-core-runtime},
 * and published the result as {@code querySearched}. A unit test that injected an issued set into
 * {@code refinementHints} would pass while that second derivation was still in place — which is the
 * one hazard this test exists to catch. So it builds a real Lucene index, runs a real search through
 * {@code RetrievalService}, and binds the advertised tokens to the ones the query was actually built
 * from.
 */
class QueryExpandedHintEndToEndTest {

    private static final String QUERY_EXPANDED = "search.query_expanded";

    /**
     * Deliberately a {@code config.property}, not a {@code java.class}.
     *
     * <p>{@code Bm25SuppressionPolicy} (features 133/137) drops a BM25 row whose {@code name} shares
     * no whole identifier token with the query, and it applies ONLY to the {@code java.} / {@code test.}
     * kind prefixes. This class is about the refinement HINT, and the hint is not emitted for an empty
     * visible page — so a {@code java.class} fixture named for an unrelated noun would be suppressed and
     * every assertion here would read as "the hint is wrong" when it really meant "the row was dropped
     * by an unrelated policy".
     *
     * <p>Putting the identifier in the NAME would dodge suppression but reintroduce the PROBE path,
     * which answers camelCase name queries under both modes and would make the mode irrelevant. A
     * non-suppressible kind avoids both traps at once.
     */
    private static Artifact artifact(String name, String body) {
        String id = "config.property:com.acme." + name;
        return new Artifact(id, "config.property", "core", name, "com.acme." + name, "summary", body,
                "src/main/resources/" + name + ".properties", Map.of(), "test-fixture", "gen-351",
                List.of(new Evidence("test-fixture", "src/main/resources/" + name + ".properties",
                        1, 1, name, "fixture", Confidence.EXACT)));
    }

    private static RetrievalService serviceIn(String mode) {
        Map<String, Object> search = new HashMap<>();
        search.put("tokenization", mode);
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of("search", search), List.of(), Map.of(), null);

        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.configure(profile, d -> { });
        lucene.index(List.of(
                // Every query this class probes must MATCH something: refinementHints early-returns on
                // an empty visible page, so a query with no rows produces no hint and the assertions
                // below would read as "the hint is wrong" when they really mean "the fixture is thin".
                artifact("Widget", "config.property:com.acme.Widget config.property Widget com.acme.Widget "
                        + "ContainerSearchService findByUserId aValue XMLHttpRequest"),
                artifact("Ledger", "config.property:com.acme.Ledger config.property Ledger com.acme.Ledger "
                        + "PatientServiceImpl savePatient")),
                "gen-351");
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), Path.of("."));
    }

    private static AgentNavigationResponse<RankedResult> search(RetrievalService service, String query) {
        return service.searchArtifactsForAgent(query, null, null, RetrievalControls.defaults());
    }

    @SuppressWarnings("unchecked")
    private static List<String> querySearched(AgentNavigationResponse<RankedResult> response) {
        for (RefinementHint hint : response.refinementHints()) {
            if (QUERY_EXPANDED.equals(hint.reason())) {
                return (List<String>) hint.suggestedPatch().get("querySearched");
            }
        }
        return null;
    }

    private static Set<String> matchedTokens(AgentNavigationResponse<RankedResult> response) {
        Set<String> tokens = new LinkedHashSet<>();
        for (RankedResult row : response.data()) {
            if (row.matchPhase() == MatchPhase.BM25) {
                tokens.addAll(row.matchedTokens());
            }
        }
        return tokens;
    }

    /**
     * The three-way binding, in identifier-aware mode: the issued set, what the rows say drove the
     * match, and what the hint advertises are the SAME ordered list. This is the assertion a
     * re-deriving hint cannot satisfy — the expander would contribute {@code xml} and {@code http}
     * for an acronym the chain fuses into {@code xmlhttp}.
     */
    @Test
    void identifierAwareBindsIssuedTokensToMatchedTokensToQuerySearched() {
        AgentNavigationResponse<RankedResult> response =
                search(serviceIn("identifier-aware"), "findByUserId");

        List<String> advertised = querySearched(response);
        assertThat(advertised)
                .as("the hint must fire for a camelCase query that decomposes")
                .isNotNull()
                .containsExactly("findbyuserid", "find", "by", "user", "id");
        assertThat(matchedTokens(response))
                .as("matchedTokens and querySearched must name the same tokens")
                .containsExactlyElementsOf(advertised);
    }

    /**
     * The discriminating case. {@code XMLHttpRequest} is one of only three inputs where the expander
     * and the chain disagree: the expander yields {@code xml} + {@code http}, the chain yields
     * {@code xmlhttp}. If the hint still re-expanded, {@code xml} and {@code http} would appear here
     * — advertising two tokens no BM25 clause was built for.
     */
    @Test
    void identifierAwareNeverAdvertisesTokensTheExpanderWouldHaveAddedButTheChainDidNot() {
        AgentNavigationResponse<RankedResult> response =
                search(serviceIn("identifier-aware"), "XMLHttpRequest");

        List<String> advertised = querySearched(response);
        assertThat(advertised).isNotNull().contains("xmlhttp").doesNotContain("xml", "http");
    }

    /**
     * FR-007 reaching the hint. {@code aValue} emits the one-character constituent {@code a}, which
     * must never be advertised. Asserted here because {@code Bm25ShortTokenDropTest} can only see the
     * issued terms from inside {@code retrieval-index-lucene}; the hint lives in this module.
     */
    @Test
    void theOneCharacterConstituentNeverReachesTheHintInEitherMode() {
        for (String mode : List.of("legacy", "identifier-aware")) {
            List<String> advertised = querySearched(search(serviceIn(mode), "aValue"));
            if (advertised != null) {
                assertThat(advertised).as("mode %s", mode).doesNotContain("a");
            }
        }
    }

    /**
     * FR-018's firing rule, both directions. The comparison set is the plain whitespace-split,
     * lowercased, UNANALYZED words — deliberately not the analyzer's output — so a single rule covers
     * both modes.
     */
    @Test
    void theHintFiresOnlyWhenTheIssuedSetDiffersFromThePlainWhitespaceSplitWords() {
        for (String mode : List.of("legacy", "identifier-aware")) {
            assertThat(querySearched(search(serviceIn(mode), "findByUserId")))
                    .as("%s: a decomposing query must fire the hint", mode)
                    .isNotNull();
            assertThat(querySearched(search(serviceIn(mode), "widget")))
                    .as("%s: a single indivisible word adds nothing, so the hint must NOT fire", mode)
                    .isNull();
        }
    }

    /**
     * Legacy's advertised tokens are byte-identical to the pre-351 payload — expander constituents in
     * expander order. That order differs from the ISSUED order (analyzer tokens first), a divergence
     * that predates this feature; FR-020 keeps it verbatim rather than smuggling a fix into the
     * default path. The two remain set-equal, so the hint still names exactly the tokens the query was
     * built from.
     */
    /**
     * NOTE on the name: this asserts agreement for THIS query, not set-equality in general. The legacy
     * hint is a strict SUBSET of the issued set — {@code issuedBm25Tokens} adds analyzer tokens without
     * the {@code length >= 2} filter the hint applies, and {@code CamelCaseTokenExpander.constituents}
     * splits on {@code [^A-Za-z0-9]+} so non-Latin text yields no constituents
     * ({@code q="a b"} → issued {@code [a, b]}, hint {@code []}). The fixture below happens to be one
     * of the agreeing cases. FR-020 keeps the shipped legacy derivation and FR-018 is recorded as
     * deviated-from for legacy in spec.md's residuals; an earlier name here claimed the equality holds
     * generally, which is false.
     */
    @Test
    void legacyAdvertisesTheShippedExpanderOrderAndAgreesOnThisQuery() {
        AgentNavigationResponse<RankedResult> response =
                search(serviceIn("legacy"), "PatientServiceImpl savePatient");

        List<String> advertised = querySearched(response);
        assertThat(advertised).isNotNull().containsExactly(
                "patientserviceimpl", "patient", "service", "impl", "savepatient", "save");
        assertThat(matchedTokens(response))
                .as("same set, different order — the pre-existing divergence this feature documents")
                .containsExactlyInAnyOrderElementsOf(advertised);
    }
}
