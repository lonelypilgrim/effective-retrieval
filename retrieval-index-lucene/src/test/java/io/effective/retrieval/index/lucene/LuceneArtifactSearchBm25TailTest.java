package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Bm25TailOutcome;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 508 (FR-002, FR-003, FR-004, plan D2, T009): the opt-in BM25 tail in the Lucene lane.
 *
 * <p>The synthetic {@code com.acme} corpus is built so that {@code submit refund} short-circuits at the
 * multi-token probe: {@code SubmitOrderAction} is named after {@code submit} and its text holds {@code refund}.
 * {@code RefundPolicy}, {@code RefundLedger}, {@code RefundPolicyTest} and {@code SubmitOrderAction#cancel()}
 * hold the words only in their text. Each case first asserts its control-off precondition, so a fixture that
 * stopped short-circuiting fails loudly instead of passing vacuously.
 */
class LuceneArtifactSearchBm25TailTest {

    private static final String SHORT_CIRCUIT = "submit refund";
    private static final RetrievalControls OFF = RetrievalControls.defaults();
    private static final RetrievalControls ON = OFF.withBm25Tail(true);

    private LuceneArtifactSearch search;

    @BeforeEach
    void indexTheCorpus() {
        search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.acme.order.SubmitOrderAction", "java.class", "acme", "SubmitOrderAction",
                        "com.acme.order.SubmitOrderAction", "SubmitOrderAction submits an order and opens a refund check",
                        "src/main/java/com/acme/order/SubmitOrderAction.java"),
                artifact("java.method:com.acme.order.SubmitOrderAction#submit()", "java.method", "acme", "submit",
                        "com.acme.order.SubmitOrderAction#submit()", "submit sends the order to the queue",
                        "src/main/java/com/acme/order/SubmitOrderAction.java"),
                artifact("java.method:com.acme.order.SubmitOrderAction#cancel()", "java.method", "acme", "cancel",
                        "com.acme.order.SubmitOrderAction#cancel()", "cancel reverses a refund for the order",
                        "src/main/java/com/acme/order/SubmitOrderAction.java"),
                artifact("java.class:com.acme.refund.RefundPolicy", "java.class", "acme", "RefundPolicy",
                        "com.acme.refund.RefundPolicy", "RefundPolicy decides when a customer may submit a refund claim",
                        "src/main/java/com/acme/refund/RefundPolicy.java"),
                artifact("java.class:com.acme.refund.RefundPolicyTest", "java.class", "acme", "RefundPolicyTest",
                        "com.acme.refund.RefundPolicyTest", "RefundPolicy decides when a customer may submit a refund claim",
                        "src/test/java/com/acme/refund/RefundPolicyTest.java"),
                artifact("java.class:com.acme.refund.RefundLedger", "java.class", "acme", "RefundLedger",
                        "com.acme.refund.RefundLedger", "RefundLedger records each refund in the ledger",
                        "src/main/java/com/acme/refund/RefundLedger.java"),
                artifact("java.class:com.acme.ship.ShipNotice", "java.class", "acme", "ShipNotice",
                        "com.acme.ship.ShipNotice", "ShipNotice tells the courier to collect the parcel",
                        "src/main/java/com/acme/ship/ShipNotice.java")),
                "generation-508-bm25-tail");
    }

    private LuceneArtifactSearch.BoundedCandidates run(String query, RetrievalControls controls) {
        return search.searchCandidatesWithBounds(query, null, null, controls);
    }

    private static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    private static Set<MatchPhase> phases(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::matchPhase).collect(Collectors.toSet());
    }

    private static void assertShortCircuits(List<RankedResult> off) {
        assertThat(off).as("precondition: control-off has rows").isNotEmpty();
        assertThat(phases(off)).as("precondition: control-off short-circuits (PROBE, no BM25)")
                .contains(MatchPhase.PROBE).doesNotContain(MatchPhase.BM25);
    }

    @Test
    void anEligibleProbeKeepsEveryControlOffRowFirstAndAppendsTheBm25RowsBelow() {
        List<RankedResult> off = run(SHORT_CIRCUIT, OFF).results();
        assertShortCircuits(off);
        assertThat(ids(off)).as("precondition: control-off lacks the text-only matches")
                .doesNotContain("java.class:com.acme.refund.RefundPolicy",
                        "java.method:com.acme.order.SubmitOrderAction#cancel()");

        LuceneArtifactSearch.BoundedCandidates on = run(SHORT_CIRCUIT, ON);

        List<RankedResult> rows = on.results();
        assertThat(rows.subList(0, off.size())).as("control-off's rows lead, unchanged (id, phase, score, rank)")
                .isEqualTo(off);
        List<RankedResult> tail = rows.subList(off.size(), rows.size());
        assertThat(tail).isNotEmpty().allSatisfy(row -> assertThat(row.matchPhase()).isEqualTo(MatchPhase.BM25));
        assertThat(ids(tail)).contains("java.class:com.acme.refund.RefundPolicy",
                "java.method:com.acme.order.SubmitOrderAction#cancel()", "java.class:com.acme.refund.RefundLedger");
        assertThat(ids(rows)).as("a probe row that BM25 also finds appears once, as the probe row")
                .doesNotHaveDuplicates();
        assertThat(row(rows, "java.class:com.acme.order.SubmitOrderAction").matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(on.bm25Tail()).isEqualTo(Bm25TailOutcome.applied(tail.size()));
    }

    @Test
    void aSingleTokenQueryIsNotAppliedAndServesControlOffsList() {
        List<RankedResult> off = run("refund", OFF).results();
        assertThat(phases(off)).as("precondition: a single token already runs BM25").contains(MatchPhase.BM25);

        LuceneArtifactSearch.BoundedCandidates on = run("refund", ON);

        assertThat(on.results()).isEqualTo(off);
        assertThat(on.bm25Tail()).isEqualTo(Bm25TailOutcome.notApplied("single_token"));
    }

    @Test
    void anIneligibleProbeIsNotAppliedBecauseBm25AlreadyRan() {
        List<RankedResult> off = run("ledger submit", OFF).results();
        assertThat(phases(off)).as("precondition: no eligible probe, so BM25 ran").contains(MatchPhase.BM25)
                .doesNotContain(MatchPhase.PROBE);

        LuceneArtifactSearch.BoundedCandidates on = run("ledger submit", ON);

        assertThat(on.results()).isEqualTo(off);
        assertThat(on.bm25Tail()).isEqualTo(Bm25TailOutcome.notApplied("probe_not_eligible"));
    }

    @Test
    void aTailThatFindsOnlyProbeRowsIsNotAppliedAndServesControlOffsList() {
        List<RankedResult> off = run("ship courier", OFF).results();
        assertShortCircuits(off);

        LuceneArtifactSearch.BoundedCandidates on = run("ship courier", ON);

        assertThat(on.results()).isEqualTo(off);
        assertThat(on.bm25Tail()).isEqualTo(Bm25TailOutcome.notApplied("no_new_row"));
    }

    @Test
    void theLaneIsNotReachedForABlankQueryOrWithTheControlOff() {
        assertThat(run("   ", ON).bm25Tail()).isNull();
        assertThat(run(SHORT_CIRCUIT, OFF).bm25Tail()).isNull();
        assertThat(run("refund", OFF).bm25Tail()).isNull();
    }

    @Test
    void aLegacyTableIdReachesNoLane() {
        // Opus diff r1 Tests to add (TQ-001): the legacy db.table id path returns before the lexical lane.
        assertThat(run("db.table:ACME_REFUND submit", ON).bm25Tail()).isNull();
    }

    @Test
    void anUnopenedIndexReachesNoLane() {
        assertThat(new LuceneArtifactSearch().searchCandidatesWithBounds(SHORT_CIRCUIT, null, null, ON).bm25Tail())
                .isNull();
    }

    @Test
    void anOutcomeNeverLeaksIntoTheNextCall() {
        assertThat(run(SHORT_CIRCUIT, ON).bm25Tail()).isNotNull();

        assertThat(run(SHORT_CIRCUIT, OFF).bm25Tail()).isNull();
        assertThat(run("", ON).bm25Tail()).isNull();
    }

    @Test
    void tailRowsKeepTheBm25LanesDerankingAndScoreFloor() {
        // Opus diff r1: the floor must DROP a tail row that the unfloored tail serves, and the outcome must count
        // only what survived. The floor is taken from the unfloored scores, so it is no tuned constant.
        List<RankedResult> unfloored = run(SHORT_CIRCUIT, ON).results();
        List<RankedResult> unflooredTail = unfloored.stream().filter(r -> r.matchPhase() == MatchPhase.BM25).toList();
        double lowest = unflooredTail.stream().mapToDouble(RankedResult::score).min().orElseThrow();
        double floor = unflooredTail.stream().mapToDouble(RankedResult::score).filter(x -> x > lowest).min()
                .orElseThrow(() -> new AssertionError("precondition: the tail has two distinct scores"));
        double weakestProbe = unfloored.stream().filter(r -> r.matchPhase() != MatchPhase.BM25)
                .mapToDouble(RankedResult::score).min().orElseThrow();
        assertThat(floor).as("precondition: the floor keeps every probe row").isLessThanOrEqualTo(weakestProbe);
        RetrievalControls flooredOff = new RetrievalControls(floor, 20, 32768, 8, 8, 200, true, Set.of(), Set.of(),
                DetailLevel.STANDARD, QueryFilters.empty(), false, false);
        assertShortCircuits(run(SHORT_CIRCUIT, flooredOff).results());

        LuceneArtifactSearch.BoundedCandidates floored = run(SHORT_CIRCUIT, flooredOff.withBm25Tail(true));

        List<String> dropped = unflooredTail.stream().filter(r -> r.score() < floor).map(RankedResult::artifactId)
                .toList();
        assertThat(dropped).isNotEmpty();
        assertThat(ids(floored.results())).doesNotContainAnyElementsOf(dropped);
        assertThat(floored.results()).allSatisfy(row -> assertThat(row.score()).isGreaterThanOrEqualTo(floor));
        long kept = floored.results().stream().filter(r -> r.matchPhase() == MatchPhase.BM25).count();
        assertThat(kept).isPositive();
        assertThat(floored.bm25Tail()).isEqualTo(Bm25TailOutcome.applied((int) kept));
        RankedResult policy = row(unfloored, "java.class:com.acme.refund.RefundPolicy");
        RankedResult policyTest = row(unfloored, "java.class:com.acme.refund.RefundPolicyTest");
        assertThat(policyTest.score()).as("the test-scope twin is deranked like any BM25 row")
                .isLessThan(policy.score());
    }

    @Test
    void theCountIncludesATailMemberCollapsedUnderAProbeType() {
        RetrievalControls collapsing = ON.withCollapseMembers(true);
        List<RankedResult> off = run(SHORT_CIRCUIT, OFF.withCollapseMembers(true)).results();
        assertShortCircuits(off);

        LuceneArtifactSearch.BoundedCandidates on = run(SHORT_CIRCUIT, collapsing);

        RankedResult action = row(on.results(), "java.class:com.acme.order.SubmitOrderAction");
        assertThat(action.matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(ids(action.members())).as("the tail-only member nests under the probe type row")
                .contains("java.method:com.acme.order.SubmitOrderAction#cancel()");
        long topLevelBm25 = on.results().stream().filter(r -> r.matchPhase() == MatchPhase.BM25).count();
        long nestedBm25 = on.results().stream().flatMap(r -> r.members().stream())
                .filter(m -> m.matchPhase() == MatchPhase.BM25).count();
        assertThat(nestedBm25).as("at least the cancel() member is nested").isPositive();
        assertThat(on.bm25Tail().appendedCount()).as("counted before member collapse: top-level and nested")
                .isEqualTo((int) (topLevelBm25 + nestedBm25));
        assertThat(on.bm25Tail()).isEqualTo(run(SHORT_CIRCUIT, ON).bm25Tail());
    }

    private static RankedResult row(List<RankedResult> rows, String id) {
        return rows.stream().filter(r -> r.artifactId().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError(id + " not in " + ids(rows)));
    }
}
