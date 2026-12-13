package io.effective.retrieval.mcp.trace;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-016a, FR-017): the four counts, asserted to EXACT hand-derived values.
 *
 * <p>Every number here was worked out from the fixture by hand before the code ran. That is the
 * point: a count asserted with {@code size > 0} would pass against an implementation that counted
 * the wrong thing, and the four blocked items would then be decided on a number nobody checked.
 *
 * <p>Populations are asserted alongside every value. `#223` is the reason: a count over a
 * population that cannot vary tells a reader nothing, so FR-017 makes the denominator part of the
 * contract rather than a nicety.
 */
class TraceSummariserCountsTest {

    private final TraceSummariser summariser = new TraceSummariser(TraceConfigResources.load());

    private TraceSummariser.CountResult count(TraceSummariser.Summary summary, String name) {
        return summary.generations().stream()
                .flatMap(block -> block.counts().stream())
                .filter(result -> result.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("count not published: " + name));
    }

    // ------------------------------------------------- (a) composite vs primitive

    @Test
    void trajectoryCountsSessionsNotCalls(@TempDir Path dir) throws Exception {
        // s1 reaches a composite tool; s2 and s3 chain primitives only. Hand-derived: 1 vs 2.
        TraceRecordFixture.session("s1", "g1")
                .call("search_artifacts", "g1").call("assemble_related_context", "g1").writeTo(dir);
        TraceRecordFixture.session("s2", "g1")
                .call("search_artifacts", "g1").call("get_code_fragment", "g1").writeTo(dir);
        TraceRecordFixture.session("s3", "g1").call("search_source", "g1").writeTo(dir);

        TraceSummariser.CountResult result =
                count(summariser.summarise(dir), "compositeVsPrimitiveTrajectories");

        assertThat(result.value()).isEqualTo(Map.of("composite", 1, "primitive", 2));
        assertThat(result.population()).isEqualTo(Map.of("sessionsWithCallsInGeneration", 3));
        assertThat(result.blockedItem()).isEqualTo("empryo-rank-4");
    }

    @Test
    void aSessionWithNoCallsInflatesNeitherTrajectoryArm(@TempDir Path dir) throws Exception {
        TraceRecordFixture.session("s1", "g1").call("search_artifacts", "g1").writeTo(dir);
        TraceRecordFixture.session("empty", "g1").writeTo(dir);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(count(summary, "compositeVsPrimitiveTrajectories").value())
                .isEqualTo(Map.of("composite", 0, "primitive", 1));
        assertThat(count(summary, "compositeVsPrimitiveTrajectories").population())
                .as("a zero-call session is in no slice, so it is not in the denominator either")
                .isEqualTo(Map.of("sessionsWithCallsInGeneration", 1));
        assertThat(summary.sessionsWithZeroCalls()).isEqualTo(1);
        assertThat(summary.sessionsRead()).isEqualTo(2);
    }

    // ------------------------------------------------------- (b) repeat incidence

    @Test
    void repeatCountPublishesBothEventsAndGroups(@TempDir Path dir) throws Exception {
        // search_artifacts with digest A occurs 3x (2 events), search_source with B 2x (1 event).
        // Two groups, three events, over 6 calls.
        TraceRecordFixture.session("s1", "g1")
                .call("search_artifacts", TraceEntry.OUTCOME_OK, "g1", "A", null)
                .call("search_artifacts", TraceEntry.OUTCOME_OK, "g1", "A", null)
                .call("search_artifacts", TraceEntry.OUTCOME_OK, "g1", "A", null)
                .call("search_source", TraceEntry.OUTCOME_OK, "g1", "B", null)
                .call("search_source", TraceEntry.OUTCOME_OK, "g1", "B", null)
                .call("get_tool_docs", TraceEntry.OUTCOME_OK, "g1", "C", null)
                .writeTo(dir);

        TraceSummariser.CountResult result = count(summariser.summarise(dir), "repeatCallIncidence");

        assertThat(result.value())
                .as("rank 7 single-flight sizing needs both numbers, not one under a shared name")
                .isEqualTo(Map.of("events", 3, "groups", 2));
        assertThat(result.population()).isEqualTo(Map.of("calls", 6));
    }

    @Test
    void sameDigestOnDifferentToolsIsNotARepeat(@TempDir Path dir) throws Exception {
        TraceRecordFixture.session("s1", "g1")
                .call("search_artifacts", TraceEntry.OUTCOME_OK, "g1", "SAME", null)
                .call("search_source", TraceEntry.OUTCOME_OK, "g1", "SAME", null)
                .writeTo(dir);

        assertThat(count(summariser.summarise(dir), "repeatCallIncidence").value())
                .isEqualTo(Map.of("events", 0, "groups", 0));
    }

    @Test
    void repeatsInDifferentSessionsAreNotGrouped(@TempDir Path dir) throws Exception {
        TraceRecordFixture.session("s1", "g1")
                .call("search_artifacts", TraceEntry.OUTCOME_OK, "g1", "A", null).writeTo(dir);
        TraceRecordFixture.session("s2", "g1")
                .call("search_artifacts", TraceEntry.OUTCOME_OK, "g1", "A", null).writeTo(dir);

        assertThat(count(summariser.summarise(dir), "repeatCallIncidence").value())
                .isEqualTo(Map.of("events", 0, "groups", 0));
    }

    // ---------------------------------------------------- (c) hit-list follow-through

    @Test
    void followThroughCountsAnyLaterFragmentNotOnlyTheNextCall(@TempDir Path dir) throws Exception {
        // The rule is pinned as ANY later fragment (research D10 / FR-016a(c)). Here the fragment
        // is two calls after the hit list, so an "immediately next" reading would score 0.
        TraceRecordFixture.session("s1", "g1")
                .call("search_artifacts", "g1")
                .call("get_tool_docs", "g1")
                .call("get_code_fragment", "g1")
                .writeTo(dir);

        TraceSummariser.CountResult result = count(summariser.summarise(dir), "hitListFollowThrough");

        assertThat(result.value()).isEqualTo(Map.of("followed", 1));
        assertThat(result.population()).isEqualTo(Map.of("successfulHitListCalls", 1));
    }

    @Test
    void aFragmentBeforeTheHitListDoesNotCount(@TempDir Path dir) throws Exception {
        TraceRecordFixture.session("s1", "g1")
                .call("get_code_fragment", "g1")
                .call("search_artifacts", "g1")
                .writeTo(dir);

        assertThat(count(summariser.summarise(dir), "hitListFollowThrough").value())
                .isEqualTo(Map.of("followed", 0));
    }

    @Test
    void afailedHitListIsNotInThePopulationAndAFailedFragmentDoesNotSatisfyIt(@TempDir Path dir)
            throws Exception {
        TraceRecordFixture.session("s1", "g1")
                .call("search_artifacts", TraceEntry.OUTCOME_TOOL_ERROR, "g1", "A", null)
                .call("get_code_fragment", "g1")
                .writeTo(dir);
        TraceRecordFixture.session("s2", "g1")
                .call("search_artifacts", "g1")
                .call("get_code_fragment", TraceEntry.OUTCOME_TOOL_ERROR, "g1", "B", null)
                .writeTo(dir);

        TraceSummariser.CountResult result = count(summariser.summarise(dir), "hitListFollowThrough");

        assertThat(result.value()).isEqualTo(Map.of("followed", 0));
        assertThat(result.population()).isEqualTo(Map.of("successfulHitListCalls", 1));
    }

    // ------------------------------------------------- (d) identifier-shaped arrivals

    @Test
    void identifierArrivalsCountOnlyBareIdentifiersOnMappedPairs(@TempDir Path dir) throws Exception {
        // 4 calls on the mapped pair: 1 bare identifier, 1 path, 1 glob, 1 identifier+glob.
        // Hand-derived numerator: 1. Population: 4.
        TraceRecordFixture.session("s1", "g1")
                .sourceSearch("g1", true, false, false)
                .sourceSearch("g1", false, true, false)
                .sourceSearch("g1", false, false, true)
                .sourceSearch("g1", true, false, true)
                .writeTo(dir);

        TraceSummariser.CountResult result =
                count(summariser.summarise(dir), "identifierShapedArrivals");

        assertThat(result.value()).isEqualTo(Map.of("identifierShaped", 1,
                "byPair", Map.of("search_source.query", 1)));
        assertThat(result.population()).isEqualTo(Map.of("callsOnPredicateBearingPairs", 4,
                "byPair", Map.of("search_source.query", 4)));
        assertThat(result.blockedItem()).isEqualTo("roadmap-247");
    }

    @Test
    void aHandEditedPathShapedIdentifierIsExcluded(@TempDir Path dir) throws Exception {
        // The path and glob exclusions are defence against records the capture path cannot emit --
        // DerivedPredicates' identifier grammar already excludes both characters. The summariser
        // reads FILES, so the clauses are exercised the only way they can be: on a hand-authored
        // record carrying a combination no capture would produce. Without this, deleting
        // `!containsPathSeparator` from the rule breaks no test.
        TraceRecordFixture.session("s1", "g1")
                .sourceSearch("g1", true, true, false)
                .writeTo(dir);

        TraceSummariser.CountResult result =
                count(summariser.summarise(dir), "identifierShapedArrivals");

        assertThat(result.value()).isEqualTo(Map.of("identifierShaped", 0,
                "byPair", Map.of("search_source.query", 0)));
        assertThat(result.population()).isEqualTo(Map.of("callsOnPredicateBearingPairs", 1,
                "byPair", Map.of("search_source.query", 1)));
    }

    @Test
    void arrivalsArePublishedPerPairSoOneToolsRateIsNotReportedAsAnothers(@TempDir Path dir)
            throws Exception {
        // The defect the third final review found: a single pooled number under a source-search
        // name. Here search_source contributes 0 of 1 and resolve_symbol 2 of 2 -- a pooled
        // "2 of 3" would be read as the source-search rate and decide ROADMAP #247 wrongly.
        TraceRecordFixture.session("s1", "g1")
                .sourceSearch("g1", false, true, false)
                .call("resolve_symbol", TraceEntry.OUTCOME_OK, "g1", "R1",
                        Map.of("name", new PredicateSet(true, false, false, false)))
                .call("resolve_symbol", TraceEntry.OUTCOME_OK, "g1", "R2",
                        Map.of("name", new PredicateSet(true, false, false, false)))
                .writeTo(dir);

        TraceSummariser.CountResult result =
                count(summariser.summarise(dir), "identifierShapedArrivals");

        assertThat(result.value()).isEqualTo(Map.of("identifierShaped", 2,
                "byPair", Map.of("search_source.query", 0, "resolve_symbol.name", 2)));
        assertThat(result.population()).isEqualTo(Map.of("callsOnPredicateBearingPairs", 3,
                "byPair", Map.of("search_source.query", 1, "resolve_symbol.name", 2)));
    }

    @Test
    void aCallOnAnUnmappedToolNeverEntersThePopulation(@TempDir Path dir) throws Exception {
        TraceRecordFixture.session("s1", "g1")
                .call("get_tool_docs", TraceEntry.OUTCOME_OK, "g1", "A",
                        Map.of("query", new PredicateSet(true, false, false, false)))
                .writeTo(dir);

        assertThat(count(summariser.summarise(dir), "identifierShapedArrivals").population())
                .isEqualTo(Map.of("callsOnPredicateBearingPairs", 0, "byPair", Map.of()));
    }

    // --------------------------------------------------------------- shared shape

    @Test
    void everyPublishedCountCarriesItsPopulationAndBlockedItem(@TempDir Path dir) throws Exception {
        TraceRecordFixture.session("s1", "g1").call("search_artifacts", "g1").writeTo(dir);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(summary.generations()).hasSize(1);
        assertThat(summary.generations().get(0).counts()).hasSize(4);
        for (TraceSummariser.CountResult result : summary.generations().get(0).counts()) {
            assertThat(result.population())
                    .as("count '%s' published a bare number (FR-017)", result.name())
                    .isNotEmpty();
            assertThat(result.blockedItem()).isNotBlank();
        }
    }

    @Test
    void anEmptyDirectoryIsAnExplicitEmptyResultNotAnError(@TempDir Path dir) throws Exception {
        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(summary.sessionsRead()).isZero();
        assertThat(summary.entriesRead()).isZero();
        assertThat(summary.generations()).isEmpty();
    }
}
