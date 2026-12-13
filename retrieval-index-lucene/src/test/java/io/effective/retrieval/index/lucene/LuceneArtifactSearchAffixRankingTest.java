package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 066 — the affix-stripped domain-core promotion in {@code LuceneArtifactSearch.probeMatches}:
 * a plain domain query surfaces a framework-affixed type as a strong (0.95) match above incidental
 * substrings and below exact-name (1.0), even when {@code contains()} would not match.
 */
class LuceneArtifactSearchAffixRankingTest {

    private static final String PROD = "module/src/main/java/com/example/";

    @Test
    void plainDomainQueryPromotesAffixedTypeAboveIncidentalSubstring() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.IbatisOrganizationDao", "java.class", "org",
                        "IbatisOrganizationDao", "com.example.IbatisOrganizationDao",
                        "persists organizations", PROD + "IbatisOrganizationDao.java"),
                artifact("java.class:com.example.Organization", "java.class", "org",
                        "Organization", "com.example.Organization", "domain model",
                        PROD + "Organization.java"),
                artifact("java.class:com.example.OrganizationalChart", "java.class", "org",
                        "OrganizationalChart", "com.example.OrganizationalChart", "rendering",
                        PROD + "OrganizationalChart.java")),
                "generation-066");

        List<RankedResult> results = search.search("organization", null, null, DEFAULT_CONTROLS);

        RankedResult affixed = byId(results, "java.class:com.example.IbatisOrganizationDao");
        assertThat(affixed.matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(affixed.score()).isCloseTo(0.95, within(0.0001));
        assertThat(affixed.explanation()).isEqualTo("Affix-stripped domain-core probe match");
        assertThat(affixed.matchedFields()).containsExactly("name");
        assertThat(affixed.matchedTokens()).containsExactly("organization");

        RankedResult clean = byId(results, "java.class:com.example.Organization");
        assertThat(clean.score()).isCloseTo(1.0, within(0.0001));
        RankedResult incidental = byId(results, "java.class:com.example.OrganizationalChart");
        assertThat(incidental.score()).isCloseTo(0.85, within(0.0001));

        // Exact-name (1.0) > affix-stripped domain core (0.95) > incidental contains (0.85).
        assertThat(rankOf(results, "java.class:com.example.Organization"))
                .isLessThan(rankOf(results, "java.class:com.example.IbatisOrganizationDao"));
        assertThat(rankOf(results, "java.class:com.example.IbatisOrganizationDao"))
                .isLessThan(rankOf(results, "java.class:com.example.OrganizationalChart"));
    }

    @Test
    void affixedQueryAndPlainQueryConvergeIncludingTheContainsMissCase() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.IbatisOrganizationDao", "java.class", "org",
                        "IbatisOrganizationDao", "com.example.IbatisOrganizationDao",
                        "persists organizations", PROD + "IbatisOrganizationDao.java")),
                "generation-066");

        // "organizationservice" is NOT a substring of "ibatisorganizationdao", so the 0.85 contains
        // branch never surfaces the artifact — only the domain-core branch (operating on the all-docs
        // loop) can, proving independence from contains().
        RankedResult viaAffixedQuery = byId(
                search.search("OrganizationService", null, null, DEFAULT_CONTROLS),
                "java.class:com.example.IbatisOrganizationDao");
        RankedResult viaPlainQuery = byId(
                search.search("organization", null, null, DEFAULT_CONTROLS),
                "java.class:com.example.IbatisOrganizationDao");

        assertThat(viaAffixedQuery.score()).isCloseTo(0.95, within(0.0001));
        assertThat(viaAffixedQuery.matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(viaPlainQuery.score()).isCloseTo(0.95, within(0.0001));
    }

    @Test
    void regressionSafetyExactAndContainsMatchesAreUnchangedAndIncidentalIsNotPromoted() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.Order", "java.class", "order", "Order",
                        "com.example.Order", "domain model", PROD + "Order.java"),
                artifact("java.class:com.example.ReorderService", "java.class", "order",
                        "ReorderService", "com.example.ReorderService", "reorders items",
                        PROD + "ReorderService.java")),
                "generation-066");

        List<RankedResult> results = search.search("order", null, null, DEFAULT_CONTROLS);

        RankedResult exact = byId(results, "java.class:com.example.Order");
        assertThat(exact.score()).isCloseTo(1.0, within(0.0001));
        // ReorderService core is [reorder] (⊉ [order]) so it must NOT be promoted to 0.95; it stays a
        // plain contains match ("reorderservice".contains("order")) at 0.85.
        RankedResult reorder = byId(results, "java.class:com.example.ReorderService");
        assertThat(reorder.score()).isCloseTo(0.85, within(0.0001));
        assertThat(reorder.explanation()).isEqualTo("Partial deterministic identifier probe matched");
    }

    @Test
    void customConfiguredSuffixDrivesPromotionProvingTheProbeReadsCurrentSettings() {
        // "Gateway" is not a default suffix. Under defaults, OrderGateway's core equals its
        // constituents [order, gateway] (not affixed) → no promotion. With a custom suffix list the
        // probe must strip Gateway and promote — proving probeMatches reads currentSettings() affixes.
        LuceneArtifactSearch defaults = new LuceneArtifactSearch();
        defaults.index(List.of(
                artifact("java.class:com.example.OrderGateway", "java.class", "order", "OrderGateway",
                        "com.example.OrderGateway", "routes orders", PROD + "OrderGateway.java")),
                "generation-066");
        assertThat(byId(defaults.search("order", null, null, DEFAULT_CONTROLS),
                "java.class:com.example.OrderGateway").score()).isCloseTo(0.85, within(0.0001));

        LuceneArtifactSearch custom = new LuceneArtifactSearch();
        custom.index(List.of(
                artifact("java.class:com.example.OrderGateway", "java.class", "order", "OrderGateway",
                        "com.example.OrderGateway", "routes orders", PROD + "OrderGateway.java")),
                "generation-066");
        custom.configure(new io.effective.retrieval.core.api.model.ProjectProfile("p",
                java.nio.file.Path.of("."), List.of(), List.of(),
                java.util.Map.of("search", java.util.Map.of("affixSuffixes", List.of("Gateway"))),
                List.of(), java.util.Map.of(), null), d -> {});

        RankedResult promoted = byId(custom.search("order", null, null, DEFAULT_CONTROLS),
                "java.class:com.example.OrderGateway");
        assertThat(promoted.score()).isCloseTo(0.95, within(0.0001));
        assertThat(promoted.explanation()).isEqualTo("Affix-stripped domain-core probe match");
    }

    @Test
    void multiTokenWhitespaceQueryPromotionPersistsThroughTheMultiTokenEarlyReturn() {
        // Two whitespace tokens → multiTokenProbe fires and early-returns. The probeMatches 0.95
        // promotion is already in the candidate list before that return, so it must survive and win
        // rank() dedup over any 0.9 multi-token result for the same artifact (reviewer concern I7).
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.IbatisCustomerOrganizationDao", "java.class", "org",
                        "IbatisCustomerOrganizationDao", "com.example.IbatisCustomerOrganizationDao",
                        "persists customer organizations", PROD + "IbatisCustomerOrganizationDao.java")),
                "generation-066");

        RankedResult result = byId(search.search("customer organization", null, null, DEFAULT_CONTROLS),
                "java.class:com.example.IbatisCustomerOrganizationDao");

        assertThat(result.matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(result.score()).isCloseTo(0.95, within(0.0001));
        assertThat(result.matchedTokens()).containsExactly("customer", "organization");
    }

    @Test
    void affixPromotedScoreStillComposesWithTestScopeDeranking() {
        // The 0.95 strong-domain score flows through applyDeranking like every other score: a
        // test-scope affixed artifact is promoted then multiplied by the default 0.7 factor.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "order", "OrderService",
                        "com.example.OrderService", "orders",
                        "module/src/test/java/com/example/OrderService.java")),
                "generation-066");

        RankedResult result = byId(search.search("order", null, null, DEFAULT_CONTROLS),
                "java.class:com.example.OrderService");

        assertThat(result.matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(result.score()).isCloseTo(0.95 * 0.7, within(0.0001));
        assertThat(result.explanation()).isEqualTo("Affix-stripped domain-core probe match");
    }

    private static RankedResult byId(List<RankedResult> results, String id) {
        return results.stream().filter(r -> r.artifactId().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("Missing result " + id + " in " + results));
    }

    private static int rankOf(List<RankedResult> results, String id) {
        for (int i = 0; i < results.size(); i++) {
            if (results.get(i).artifactId().equals(id)) {
                return i;
            }
        }
        throw new AssertionError("Missing result " + id);
    }
}
