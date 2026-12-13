package io.effective.retrieval.core.runtime.trace;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T005, FR-003, TQ-003) — the pure URL specificity matcher. Literal &gt; {var} &gt; *;
 * trailing-slash normalized; unequal segment counts match only when a trailing {@code *} absorbs the
 * remainder; {@code ${...}} property placeholders are LITERAL tokens; ties tie-broken by id; each
 * result carries an exact human-readable reason; a non-matching pattern returns no match.
 */
class UrlSpecificityMatcherTest {

    private final UrlSpecificityMatcher matcher = new UrlSpecificityMatcher();

    @Test
    void literalRanksMoreSpecificThanVarWhichRanksMoreSpecificThanWildcard() {
        int literal = matcher.match("/users/list", "/users/list").orElseThrow().specificityRank();
        int templated = matcher.match("/users/list", "/users/{name}").orElseThrow().specificityRank();
        int wildcard = matcher.match("/users/list", "/users/*").orElseThrow().specificityRank();

        // 0 == most specific; rank strictly increases as segments become less specific.
        assertThat(literal).isEqualTo(0);
        assertThat(literal).isLessThan(templated);
        assertThat(templated).isLessThan(wildcard);
    }

    @Test
    void trailingSlashNormalizedOnBothQueryAndPattern() {
        assertThat(matcher.match("/users/list/", "/users/list")).isPresent();
        assertThat(matcher.match("/users/list", "/users/list/")).isPresent();
        assertThat(matcher.match("/users/list/", "/users/list/").orElseThrow().specificityRank()).isEqualTo(0);
    }

    @Test
    void unequalSegmentCountMatchesOnlyWhenTrailingWildcardAbsorbsRemainder() {
        // /legacy/* absorbs /legacy/report/v2 (two trailing segments).
        assertThat(matcher.match("/legacy/report/v2", "/legacy/*")).isPresent();
        // No trailing wildcard: a shorter pattern does NOT match a longer query.
        assertThat(matcher.match("/legacy/report/v2", "/legacy/report")).isEmpty();
        // A longer pattern (no wildcard) does NOT match a shorter query.
        assertThat(matcher.match("/legacy", "/legacy/report")).isEmpty();
    }

    @Test
    void propertyPlaceholderTreatedAsLiteralTokenMatchedByExactStringEquality() {
        // ${base.path} is kept verbatim by the extractor; it matches only the literal "${base.path}" segment.
        assertThat(matcher.match("/${base.path}/list", "/${base.path}/list")).isPresent();
        assertThat(matcher.match("/api/list", "/${base.path}/list")).isEmpty();
        // It must NOT be treated as a path-variable: a placeholder segment scores as a literal.
        TraceUrlMatch placeholder = matcher.match("/${base.path}/list", "/${base.path}/list").orElseThrow();
        assertThat(placeholder.specificityRank()).isEqualTo(0);
    }

    @Test
    void nonMatchingPatternReturnsNoMatchNotAFabricatedLowRankMatch() {
        assertThat(matcher.match("/orders", "/users/{id}")).isEmpty();
        assertThat(matcher.match("/users/123", "/accounts/{id}")).isEmpty();
    }

    @Test
    void variableSegmentMatchesAnyLiteralButScoresAsTemplated() {
        TraceUrlMatch m = matcher.match("/users/42", "/users/{id}").orElseThrow();
        assertThat(m.specificityRank()).isGreaterThan(0);
        assertThat(m.specificityReason()).contains("1 path-variable(s)");
    }

    @Test
    void eachResultCarriesAHumanReadableSpecificityReason() {
        assertThat(matcher.match("/users/list", "/users/list").orElseThrow().specificityReason())
                .isEqualTo("2 literal segment(s), 0 path-variable(s), 0 wildcard(s)");
        assertThat(matcher.match("/users/42", "/users/{id}").orElseThrow().specificityReason())
                .isEqualTo("1 literal segment(s), 1 path-variable(s), 0 wildcard(s)");
        assertThat(matcher.match("/legacy/report", "/legacy/*").orElseThrow().specificityReason())
                .isEqualTo("1 literal segment(s), 0 path-variable(s), 1 wildcard(s)");
    }

    @Test
    void equalSpecificityTiesAreTieBrokenDeterministicallyByCandidateId() {
        // Two candidates with identical specificity (both fully literal) — the ranker must order by id.
        List<UrlSpecificityMatcher.RankedCandidate> ranked = matcher.rank("/users/list", List.of(
                new UrlSpecificityMatcher.Candidate("spring.endpoint:zeta", List.of("/users/list")),
                new UrlSpecificityMatcher.Candidate("spring.endpoint:alpha", List.of("/users/list"))));
        assertThat(ranked).hasSize(2);
        assertThat(ranked.get(0).candidateId()).isEqualTo("spring.endpoint:alpha");
        assertThat(ranked.get(1).candidateId()).isEqualTo("spring.endpoint:zeta");
        // Same specificity rank for both (a tie).
        assertThat(ranked.get(0).match().specificityRank()).isEqualTo(ranked.get(1).match().specificityRank());
    }

    @Test
    void rankReturnsLiteralAboveTemplatedWhenBothMatch() {
        List<UrlSpecificityMatcher.RankedCandidate> ranked = matcher.rank("/users/list", List.of(
                new UrlSpecificityMatcher.Candidate("spring.endpoint:templated", List.of("/users/{name}")),
                new UrlSpecificityMatcher.Candidate("spring.endpoint:literal", List.of("/users/list"))));
        assertThat(ranked).hasSize(2);
        assertThat(ranked.get(0).candidateId()).isEqualTo("spring.endpoint:literal");
        assertThat(ranked.get(1).candidateId()).isEqualTo("spring.endpoint:templated");
    }

    @Test
    void rankPicksMostSpecificPatternAmongACandidatesMultiplePatterns() {
        // A candidate with both a literal and a wildcard pattern is scored by its MOST specific match.
        UrlSpecificityMatcher.Candidate multi = new UrlSpecificityMatcher.Candidate(
                "spring.endpoint:multi", List.of("/users/*", "/users/list"));
        Optional<TraceUrlMatch> best = matcher.bestMatch("/users/list", multi.urlPatterns());
        assertThat(best).isPresent();
        assertThat(best.orElseThrow().specificityRank()).isEqualTo(0);
        assertThat(best.orElseThrow().matchedPattern()).isEqualTo("/users/list");
    }
}
