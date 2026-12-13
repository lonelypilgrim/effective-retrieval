package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.runtime.service.search.SubjectAnchorPromotion.Moved;
import io.effective.retrieval.core.runtime.service.search.SubjectAnchorPromotion.Outcome;
import io.effective.retrieval.core.runtime.service.search.SubjectAnchorPromotion.Reason;
import io.effective.retrieval.core.runtime.service.search.SubjectAnchorPromotion.Served;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.ResolvedSubject;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.Resolution;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.SubjectSeedResult;
import io.effective.retrieval.core.runtime.shaping.HintQueryTerms;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/**
 * Feature 402 — the step as a pure function over {@link RankedResult} lists (FR-004..FR-011, FR-014).
 *
 * <p>Four shapes live here and NOT at the service level, because the real pipeline cannot build them
 * (research R9): an all-BM25 block has one confidence band, so a {@code minConfidence} floor cannot
 * remove the rows ahead of an anchor while keeping it (F5a, F5b); a mixed-phase block puts the anchor
 * first by phase order (F12); and an indexed artifact always has a path (F13). The substitution is
 * recorded in the spec's TQ-007.
 */
class SubjectAnchorPromotionTest {

    private static final Map<String, Object> QUERY_REF = Map.of("queryTerms", List.of("lost", "orchestrator"));

    // ------------------------------------------------------------------ the step (FR-004..FR-007)

    @Test
    void anchorsMoveBelowTheLeadingRowKeepingBothRelativeOrdersAndRanksAreRenumbered() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"),
                row("A", 3, "src/A.java"), row("m3", 4, "src/M3.java"), row("B", 5, "src/B.java"),
                row("m4", 6, "src/M4.java"));

        Outcome outcome = apply(block, subjects("A", "B"), true);

        assertThat(ids(outcome.promoted())).containsExactly("m1", "A", "B", "m2", "m3", "m4");
        assertThat(outcome.promoted()).extracting(RankedResult::rank).containsExactly(1, 2, 3, 4, 5, 6);
        assertThat(outcome.stepReason()).isNull();
        assertThat(outcome.anchors()).extracting(a -> a.artifactId()).containsExactly("A", "B");
        assertThat(outcome.anchors()).extracting(a -> a.originalIndex()).containsExactly(2, 4);
        assertThat(outcome.anchoredFileCount()).isEqualTo(2);
        assertThat(outcome.unpromoted()).isSameAs(block);
    }

    @Test
    void everyFieldButRankIsCarriedAcrossUnchanged() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"),
                row("A", 3, "src/A.java"));

        Outcome outcome = apply(block, subjects("A"), true);

        RankedResult leading = outcome.promoted().get(0);
        RankedResult movedAnchor = outcome.promoted().get(1);
        RankedResult movedOther = outcome.promoted().get(2);
        // The leading row is the same row. Restoring the original rank of the other two must give back the
        // original row byte for byte — scores, confidence, phase, matched fields, location, everything.
        assertThat(leading).isEqualTo(block.get(0));
        assertThat(movedAnchor.withRank(3)).isEqualTo(block.get(2));
        assertThat(movedOther.withRank(2)).isEqualTo(block.get(1));
        assertThat(movedAnchor.score()).isEqualTo(block.get(2).score());
    }

    @Test
    void anchorDetectionIsByArtifactIdNotByName() {
        // A row NAMED like the subject but carrying a different id is not an anchor (FR-004).
        RankedResult impostor = new RankedResult("java.class:other.Orchestrator", "java.class:other.Orchestrator",
                "Orchestrator", "other.Orchestrator", MatchPhase.BM25, 1, 0.9, List.of("bodyText"),
                "src/Other.java", true, "", Confidence.HEURISTIC, List.of(), "java.class", null, null, null,
                null, null, List.of(), 0);
        List<RankedResult> block = List.of(row("m0", 1, "src/M0.java"), impostor.withRank(2),
                row("java.class:Orchestrator", 3, "src/O.java"));

        Outcome outcome = apply(block, subjects("java.class:Orchestrator"), true);

        assertThat(ids(outcome.promoted())).containsExactly("m0", "java.class:Orchestrator",
                "java.class:other.Orchestrator");
        assertThat(outcome.anchors()).extracting(a -> a.artifactId()).containsExactly("java.class:Orchestrator");
    }

    @Test
    void aMixedPhaseBlockPutsTheAnchorAboveALaterProbeRow_F12() {
        // The one phase-crossing case the service cannot build: PROBE non-anchors above a BM25 anchor. The
        // leading PROBE row stays; the BM25 anchor is served above the second PROBE row.
        List<RankedResult> block = List.of(phased("m1", 1, MatchPhase.PROBE, "src/M1.java"),
                phased("m2", 2, MatchPhase.PROBE, "src/M2.java"), row("A", 3, "src/A.java"));

        Outcome outcome = apply(block, subjects("A"), true);

        assertThat(ids(outcome.promoted())).containsExactly("m1", "A", "m2");
        assertThat(outcome.promoted().get(0).matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(outcome.promoted().get(1).matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(outcome.promoted().get(2).matchPhase()).isEqualTo(MatchPhase.PROBE);
    }

    // ------------------------------------------------------------------ the reason ladder (FR-011)

    @Test
    void subjectSeedingOffWinsTheLadderEvenWithSubjectsPresent() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("A", 2, "src/A.java"));

        Outcome outcome = apply(block, subjects("A"), false);

        assertThat(outcome.stepReason()).isEqualTo(Reason.SUBJECT_SEED_OFF);
        assertThat(outcome.promoted()).isSameAs(block);
        assertThat(outcome.anchors()).isEmpty();
    }

    @Test
    void noSubjectThenNoAnchorRowInThatOrder() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"));

        assertThat(apply(block, new SubjectSeedResult(List.of(), List.of()), true)
                .stepReason()).isEqualTo(Reason.NO_SUBJECT);
        assertThat(apply(block, null, true).stepReason()).isEqualTo(Reason.NO_SUBJECT);
        assertThat(apply(block, subjects("A"), true).stepReason())
                .isEqualTo(Reason.NO_ANCHOR_ROW);
    }

    @Test
    void fourDistinctFilesExceedTheCapAndNothingMoves() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("A", 2, "src/A.java"),
                row("B", 3, "src/B.java"), row("C", 4, "src/C.java"), row("D", 5, "src/D.java"));

        Outcome outcome = apply(block, subjects("A", "B", "C", "D"), true);

        assertThat(outcome.stepReason()).isEqualTo(Reason.ANCHOR_CAP_EXCEEDED);
        assertThat(outcome.anchoredFileCount()).isEqualTo(4);
        assertThat(outcome.promoted()).isSameAs(block);
        assertThat(ids(outcome.promoted())).containsExactly("m1", "A", "B", "C", "D");
    }

    @Test
    void exactlyThreeFilesIsInsideTheCap() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"),
                row("A", 3, "src/A.java"), row("B", 4, "src/B.java"), row("C", 5, "src/C.java"));

        Outcome outcome = apply(block, subjects("A", "B", "C"), true);

        assertThat(outcome.stepReason()).isNull();
        assertThat(outcome.anchoredFileCount()).isEqualTo(3);
        assertThat(ids(outcome.promoted())).containsExactly("m1", "A", "B", "C", "m2");
    }

    @Test
    void twoAnchorsInOneFileCountAsOneAndThePathComesFromLocationFirst() {
        RankedResult klass = located("java.class:Gamma", 3, "src/Gamma.java");
        RankedResult method = located("java.method:Gamma#run", 4, "src/Gamma.java");
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"), klass,
                method, row("B", 5, "src/B.java"), row("C", 6, "src/C.java"));

        Outcome outcome = apply(block,
                subjects("java.class:Gamma", "java.method:Gamma#run", "B", "C"), true);

        assertThat(outcome.anchoredFileCount()).as("Gamma + Gamma#run share a file").isEqualTo(3);
        assertThat(outcome.stepReason()).isNull();
        assertThat(ids(outcome.promoted())).containsExactly("m1", "java.class:Gamma", "java.method:Gamma#run",
                "B", "C", "m2");
    }

    @Test
    void anAnchorWithNoPathCountsAsItsOwnFile_F13() {
        RankedResult pathless = new RankedResult("X", "X", "X", "", MatchPhase.BM25, 4, 0.5, List.of(),
                "", false, "", Confidence.HEURISTIC, List.of(), "java.class", null, null, null, null, null,
                List.of(), 0);
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("A", 2, "src/A.java"),
                row("B", 3, "src/B.java"), pathless, row("C", 5, "src/C.java"));

        Outcome outcome = apply(block, subjects("A", "B", "X", "C"), true);

        assertThat(outcome.anchoredFileCount()).as("three paths + one pathless anchor").isEqualTo(4);
        assertThat(outcome.stepReason()).isEqualTo(Reason.ANCHOR_CAP_EXCEEDED);
    }

    @Test
    void theCapIsTakenOverTheUnfilteredBlock() {
        // A removal pass that would drop one of the four files does not rescue the step: the cap is
        // decided at the step, before the removal passes (FR-005).
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("A", 2, "src/A.java"),
                row("B", 3, "src/B.java"), row("C", 4, "src/C.java"), row("D", 5, "src/D.java"));
        Outcome outcome = apply(block, subjects("A", "B", "C", "D"), true);

        Served served = outcome.servedOutcome(filtered(outcome.promoted(), r -> !r.artifactId().equals("D")),
                r -> !r.artifactId().equals("D"));

        assertThat(served.applied()).isFalse();
        assertThat(served.reason()).isEqualTo(Reason.ANCHOR_CAP_EXCEEDED);
    }

    @Test
    void anchorsAlreadyAtTheHeadAreAlreadyLeadingAndNothingIsRenumbered() {
        List<RankedResult> block = List.of(row("A", 1, "src/A.java"), row("B", 2, "src/B.java"),
                row("m1", 3, "src/M1.java"));

        Outcome outcome = apply(block, subjects("B", "A"), true);

        assertThat(outcome.stepReason()).isEqualTo(Reason.ALREADY_LEADING);
        assertThat(outcome.promoted()).isSameAs(block);
    }

    @Test
    void anchorsAtTheHeadButOutOfPlaceAreNotAlreadyLeading() {
        // Positions 1..k hold anchors, but a non-anchor sits between them: that is a real move.
        List<RankedResult> block = List.of(row("A", 1, "src/A.java"), row("m1", 2, "src/M1.java"),
                row("B", 3, "src/B.java"));

        Outcome outcome = apply(block, subjects("A", "B"), true);

        assertThat(outcome.stepReason()).isNull();
        assertThat(ids(outcome.promoted())).containsExactly("A", "B", "m1");
    }

    @Test
    void anchorsDirectlyBehindANonAnchorLeadingRowAreAlreadyLeading() {
        // Feature 481 (US1-3): the step would put them exactly where they are.
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("A", 2, "src/A.java"),
                row("B", 3, "src/B.java"), row("m2", 4, "src/M2.java"));

        Outcome outcome = apply(block, subjects("A", "B"), true);

        assertThat(outcome.stepReason()).isEqualTo(Reason.ALREADY_LEADING);
        assertThat(outcome.promoted()).isSameAs(block);
    }

    @Test
    void aSingleRowBlockAndABlockOfAnchorsOnlyAreAlreadyLeading() {
        List<RankedResult> single = List.of(row("A", 1, "src/A.java"));
        List<RankedResult> anchorsOnly = List.of(row("A", 1, "src/A.java"), row("B", 2, "src/B.java"));

        assertThat(apply(single, subjects("A"), true).stepReason())
                .isEqualTo(Reason.ALREADY_LEADING);
        assertThat(apply(anchorsOnly, subjects("A", "B"), true).stepReason())
                .isEqualTo(Reason.ALREADY_LEADING);
    }

    @Test
    void theSpecsFirstScenarioIsServedExactly_US1() {
        List<RankedResult> block = List.of(row("L", 1, "src/L.java"), row("x", 2, "src/X.java"),
                row("y", 3, "src/Y.java"), row("A1", 4, "src/A1.java"), row("z", 5, "src/Z.java"),
                row("A2", 6, "src/A2.java"));

        Outcome outcome = apply(block, subjects("A1", "A2"), true);

        assertThat(ids(outcome.promoted())).containsExactly("L", "A1", "A2", "x", "y", "z");
        assertThat(outcome.promoted()).extracting(RankedResult::rank).containsExactly(1, 2, 3, 4, 5, 6);
    }

    // ------------------------------------------------------------------ feature 481: the leading row and the filters

    @Test
    void theLeadingRowIsTheFirstRowThatSurvivesTheFilters() {
        // m1 will be dropped by the removal passes, so the row control-off serves first is m2. The anchor
        // goes behind m2; m1 stays where it is (it is removed either way).
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"),
                row("m3", 3, "src/M3.java"), row("A", 4, "src/A.java"));
        Predicate<RankedResult> keep = r -> !r.artifactId().equals("m1");

        Outcome outcome = apply(block, subjects("A"), true, keep);

        assertThat(ids(outcome.promoted())).containsExactly("m1", "m2", "A", "m3");
        assertThat(outcome.stepReason()).isNull();
        Served served = outcome.servedOutcome(filtered(outcome.promoted(), keep), keep);
        assertThat(served.applied()).isTrue();
        // Post-filter frames: control-off serves [m2, m3, A]; this serves [m2, A, m3].
        assertThat(served.moved()).containsExactly(new Moved("A", Resolution.UNIQUE, 3, 2));
    }

    @Test
    void anAnchorThatIsTheFirstSurvivorStaysLeadingAndTheOthersFollowIt() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("A", 2, "src/A.java"),
                row("m2", 3, "src/M2.java"), row("B", 4, "src/B.java"));
        Predicate<RankedResult> keep = r -> !r.artifactId().equals("m1");

        Outcome outcome = apply(block, subjects("A", "B"), true, keep);

        assertThat(ids(outcome.promoted())).containsExactly("m1", "A", "B", "m2");
    }

    @Test
    void aMoveTheFiltersMakeMootIsNoServedChangeAtTheStep() {
        // Pre-filter the anchor is not in place ([m1, m2, A]), so this is not already_leading. With m2
        // dropped, the anchor already follows the leading row, so the arrangement is the block itself.
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"),
                row("A", 3, "src/A.java"));
        Predicate<RankedResult> keep = r -> !r.artifactId().equals("m2");

        Outcome outcome = apply(block, subjects("A"), true, keep);

        assertThat(outcome.stepReason()).isEqualTo(Reason.NO_SERVED_CHANGE);
        assertThat(outcome.promoted()).isSameAs(block);
        assertThat(outcome.servedOutcome(filtered(block, keep), keep).reason()).isEqualTo(Reason.NO_SERVED_CHANGE);
    }

    @Test
    void whenNoRowSurvivesNothingMoves() {
        List<RankedResult> block = fiveRowBlockWithAnchorAtFour();

        Outcome outcome = apply(block, subjects("A"), true, r -> false);

        assertThat(outcome.promoted()).isSameAs(block);
        assertThat(outcome.stepReason()).isEqualTo(Reason.NO_SERVED_CHANGE);
    }

    @Test
    void theServedLexicalOrderIsTheTransformOfWhatRemains_generated() {
        // FR-002, against a reference written here and not shared with production: R is the block minus the
        // rows the appendix took and the rows the filters drop; the served order is R with its anchors moved
        // directly behind R's first row.
        java.util.Random random = new java.util.Random(481);
        int moved = 0;
        int leadingDropped = 0;
        int leadingTaken = 0;
        int notApplied = 0;
        for (int round = 0; round < 4000; round++) {
            int size = random.nextInt(10);
            List<RankedResult> block = new ArrayList<>();
            List<String> anchorIds = new ArrayList<>();
            java.util.Set<String> dropped = new java.util.HashSet<>();
            java.util.Set<String> taken = new java.util.HashSet<>();
            for (int i = 0; i < size; i++) {
                String id = "r" + i;
                // At most three anchors, one file each, so the cap never fires.
                boolean anchor = anchorIds.size() < 3 && random.nextInt(3) == 0;
                block.add(row(id, i + 1, "src/" + id + ".java"));
                if (anchor) {
                    anchorIds.add(id);
                }
                if (random.nextInt(4) == 0) {
                    dropped.add(id);
                } else if (random.nextInt(5) == 0) {
                    taken.add(id);
                }
            }
            if (anchorIds.isEmpty()) {
                continue;
            }
            Predicate<RankedResult> keep = r -> !dropped.contains(r.artifactId());

            Outcome outcome = apply(block, subjects(anchorIds.toArray(String[]::new)), true,
                    keep).withoutArtifacts(taken);
            List<String> served = ids(filtered(outcome.promoted(), keep));

            List<String> remaining = new ArrayList<>();
            for (RankedResult row : block) {
                if (!dropped.contains(row.artifactId()) && !taken.contains(row.artifactId())) {
                    remaining.add(row.artifactId());
                }
            }
            List<String> expected = new ArrayList<>();
            if (!remaining.isEmpty()) {
                expected.add(remaining.get(0));
                for (String id : remaining.subList(1, remaining.size())) {
                    if (anchorIds.contains(id)) {
                        expected.add(id);
                    }
                }
                for (String id : remaining.subList(1, remaining.size())) {
                    if (!anchorIds.contains(id)) {
                        expected.add(id);
                    }
                }
            }
            assertThat(served).as("block %s anchors %s dropped %s taken %s", ids(block), anchorIds, dropped, taken)
                    .containsExactlyElementsOf(expected);
            // "Applied" is decided on the same two sequences.
            Served outcomeServed = outcome.servedOutcome(filtered(outcome.promoted(), keep), keep);
            assertThat(outcomeServed.applied()).as("applied iff the order differs").isEqualTo(!expected.equals(remaining));
            if (!outcomeServed.applied()) {
                // The reason is already_leading exactly when the unfiltered block was already in place,
                // decided before any row was dropped or taken; every other no-change is no_served_change.
                List<String> unfilteredInPlace = new ArrayList<>();
                unfilteredInPlace.add(block.get(0).artifactId());
                ids(block).stream().skip(1).filter(anchorIds::contains).forEach(unfilteredInPlace::add);
                ids(block).stream().skip(1).filter(id -> !anchorIds.contains(id)).forEach(unfilteredInPlace::add);
                assertThat(outcomeServed.reason()).as("block %s anchors %s dropped %s taken %s", ids(block),
                        anchorIds, dropped, taken).isEqualTo(unfilteredInPlace.equals(ids(block))
                        ? Reason.ALREADY_LEADING : Reason.NO_SERVED_CHANGE);
                notApplied++;
            }
            if (!expected.equals(remaining)) {
                moved++;
            }
            if (!block.isEmpty() && dropped.contains(block.get(0).artifactId())) {
                leadingDropped++;
            }
            if (!block.isEmpty() && taken.contains(block.get(0).artifactId())) {
                leadingTaken++;
            }
        }
        // The generator must have exercised what the test is for.
        assertThat(moved).as("cases with a real move").isGreaterThan(500);
        assertThat(leadingDropped).as("cases where the filters drop the block's first row").isGreaterThan(200);
        assertThat(leadingTaken).as("cases where the appendix takes the block's first row").isGreaterThan(100);
        assertThat(notApplied).as("cases whose not-applied reason was checked").isGreaterThan(500);
    }

    @Test
    void theReasonLadderOrderIsTheRegistrysOrder() {
        assertThat(List.of(Reason.values()).stream().map(Reason::code).toList())
                .containsExactlyElementsOf(SearchDiagnosticCodes.SUBJECT_ANCHOR_NOT_APPLIED_REASONS);
    }

    // ------------------------------------------------------------------ the served outcome (FR-011, D1a)

    @Test
    void aFilterThatRemovesTheRowsAheadOfTheAnchorMakesTheMoveMoot_F5a() {
        List<RankedResult> block = fiveRowBlockWithAnchorAtFour();
        Predicate<RankedResult> keep = r -> !Set.of("m1", "m2", "m3").contains(r.artifactId());
        Outcome outcome = apply(block, subjects("A"), true, keep);
        assertThat(ids(outcome.promoted())).as("the anchor is the first survivor, so nothing moves")
                .containsExactly("m1", "m2", "m3", "A", "m4");

        Served served = outcome.servedOutcome(filtered(outcome.promoted(), keep), keep);

        assertThat(served.applied()).isFalse();
        assertThat(served.reason()).isEqualTo(Reason.NO_SERVED_CHANGE);
        assertThat(served.moved()).isEmpty();
        assertThat(served.diagnosticCode()).isEqualTo(SearchDiagnosticCodes.SUBJECT_ANCHOR_NOT_APPLIED);
    }

    @Test
    void aFilterThatRemovesOneRowAheadOfTheAnchorLeavesARealMove_F5b() {
        List<RankedResult> block = fiveRowBlockWithAnchorAtFour();
        Predicate<RankedResult> keep = r -> !r.artifactId().equals("m2");
        Outcome outcome = apply(block, subjects("A"), true, keep);

        Served served = outcome.servedOutcome(filtered(outcome.promoted(), keep), keep);

        assertThat(served.applied()).isTrue();
        assertThat(served.reason()).isNull();
        // Ranks are positions in the two POST-FILTER sequences: control-off serves [m1, m3, A, m4], so the
        // anchor was 3rd there and is 2nd now, behind the leading row.
        assertThat(served.moved()).containsExactly(new Moved("A", Resolution.UNIQUE, 3, 2));
        assertThat(served.diagnosticCode()).isEqualTo(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
    }

    @Test
    void removingEveryAnchorIsNoServedChange() {
        List<RankedResult> block = fiveRowBlockWithAnchorAtFour();
        Predicate<RankedResult> keep = r -> !r.artifactId().equals("A");
        Outcome outcome = apply(block, subjects("A"), true, keep);
        assertThat(outcome.stepReason()).as("the only row that would move is one the filters remove")
                .isEqualTo(Reason.NO_SERVED_CHANGE);
        assertThat(outcome.promoted()).isSameAs(block);

        Served served = outcome.servedOutcome(filtered(outcome.promoted(), keep), keep);

        assertThat(served.applied()).isFalse();
        assertThat(served.reason()).isEqualTo(Reason.NO_SERVED_CHANGE);
    }

    @Test
    void withNoFilterTheMoveIsAppliedWithPostFilterRanks() {
        List<RankedResult> block = fiveRowBlockWithAnchorAtFour();
        Outcome outcome = apply(block, subjects("A"), true);

        Served served = outcome.servedOutcome(outcome.promoted(), r -> true);

        assertThat(served.applied()).isTrue();
        assertThat(served.moved()).containsExactly(new Moved("A", Resolution.UNIQUE, 4, 2));
    }

    @Test
    void aStepReasonIsCarriedThroughTheServedOutcomeUnchanged() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"));
        Outcome outcome = apply(block, subjects("A"), true);

        Served served = outcome.servedOutcome(block, r -> true);

        assertThat(served.applied()).isFalse();
        assertThat(served.reason()).isEqualTo(Reason.NO_ANCHOR_ROW);
    }

    // ------------------------------------------------------------------ the decisions on Served (FR-012..FR-014)

    @Test
    void cursorControlsAreTheChainedInputWhenAppliedAndTheStrippedInputOtherwise() {
        Outcome applied = apply(fiveRowBlockWithAnchorAtFour(), subjects("A"), true);
        Served on = applied.servedOutcome(applied.promoted(), r -> true);
        Predicate<RankedResult> moot = r -> !Set.of("m1", "m2", "m3").contains(r.artifactId());
        Outcome mootOutcome = apply(fiveRowBlockWithAnchorAtFour(), subjects("A"), true, moot);
        Served off = mootOutcome.servedOutcome(filtered(mootOutcome.promoted(), moot), moot);
        RetrievalControls chained = RetrievalControls.defaults().withSubjectSeed(true).withSubjectAnchor(true)
                .withMemberSeed(true);

        assertThat(on.cursorControls(chained)).isSameAs(chained);
        // Stripped, but chained: the OTHER adjustments already made on the input survive.
        RetrievalControls stripped = off.cursorControls(chained);
        assertThat(stripped.subjectAnchor()).isFalse();
        assertThat(stripped.memberSeed()).isTrue();
        assertThat(stripped.subjectSeed()).isTrue();
    }

    @Test
    void theAppliedHintPayloadNamesWhatMovedAndWhere() {
        Outcome outcome = apply(fiveRowBlockWithAnchorAtFour(), subjects("A"), true);
        Served served = outcome.servedOutcome(outcome.promoted(), r -> true);

        Map<String, Object> payload = served.hintPayload(QUERY_REF, HintQueryTerms.HINT_TERM_BUDGET);

        assertThat(payload).containsOnlyKeys("queryTerms", "promoted", "anchoredFileCount", "servedResolutions",
                "unnamedSubjects");
        assertThat(List.copyOf(payload.keySet())).as("483 FR-006: additive, after every 481 field")
                .containsExactly("queryTerms", "promoted", "anchoredFileCount", "servedResolutions",
                        "unnamedSubjects");
        assertThat(payload.get("unnamedSubjects")).isEqualTo(0);
        assertThat(payload.get("queryTerms")).isEqualTo(List.of("lost", "orchestrator"));
        assertThat(payload.get("servedResolutions")).isEqualTo(Map.of("UNIQUE", 1, "CANDIDATES", 0));
        assertThat(payload.get("promoted")).isEqualTo(List.of(Map.of(
                "artifactId", "A", "resolution", "UNIQUE", "fromRank", 4, "toRank", 2)));
        assertThat(payload.get("anchoredFileCount")).isEqualTo(1);
        assertThat(served.message()).isEqualTo("Subject-anchor promotion moved 1 resolved subject row(s) "
                + "directly below the leading row of the lexical block; ranks are lexical-block positions "
                + "after filters, before appendix placement.");
    }

    @Test
    void theNotAppliedHintPayloadCarriesTheReasonAndTheCapWhenItFired() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("A", 2, "src/A.java"),
                row("B", 3, "src/B.java"), row("C", 4, "src/C.java"), row("D", 5, "src/D.java"));
        Served capped = apply(block, subjects("A", "B", "C", "D"), true)
                .servedOutcome(block, r -> true);
        Served noRow = apply(block, subjects("Z"), true).servedOutcome(block, r -> true);

        assertThat(capped.hintPayload(QUERY_REF, HintQueryTerms.HINT_TERM_BUDGET)).containsExactly(
                Map.entry("queryTerms", List.of("lost", "orchestrator")),
                Map.entry("reason", "anchor_cap_exceeded"),
                Map.entry("anchoredFileCount", 4),
                Map.entry("cap", 3));
        assertThat(capped.message()).isEqualTo("Subject-anchor promotion did not apply: anchor_cap_exceeded "
                + "(4 anchored files, cap 3).");
        assertThat(noRow.hintPayload(QUERY_REF, HintQueryTerms.HINT_TERM_BUDGET)).containsExactly(
                Map.entry("queryTerms", List.of("lost", "orchestrator")),
                Map.entry("reason", "no_anchor_row"));
        assertThat(noRow.message()).isEqualTo("Subject-anchor promotion did not apply: no_anchor_row.");
    }

    @Test
    void thePromotedListIsFittedToTheEchoBudgetAndTheOmissionIsReported() {
        // Three anchors with 120-byte ids: each entry costs 120 + 6 ("UNIQUE") + the framing allowance,
        // so exactly one fits a 256-byte budget and two are omitted. The fitted list is asserted exactly,
        // not merely "shorter".
        String a = "java.class:" + "a".repeat(109);
        String b = "java.class:" + "b".repeat(109);
        String c = "java.class:" + "c".repeat(109);
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"),
                row(a, 3, "src/A.java"), row(b, 4, "src/B.java"), row(c, 5, "src/C.java"));
        Served served = apply(block, subjects(a, b, c), true)
                .servedOutcome(apply(block, subjects(a, b, c), true).promoted(), r -> true);
        assertThat(served.moved()).hasSize(3);
        assertThat(SubjectAnchorPromotion.movedWireCost(served.moved().get(0))).isEqualTo(120 + 6 + 1 + 1 + 56);

        Map<String, Object> payload = served.hintPayload(QUERY_REF, HintQueryTerms.HINT_TERM_BUDGET);

        assertThat(payload.get("promoted")).isEqualTo(List.of(Map.of(
                "artifactId", a, "resolution", "UNIQUE", "fromRank", 3, "toRank", 2)));
        assertThat(payload.get("promotedOmitted")).isEqualTo(2);
        assertThat(payload).containsOnlyKeys("queryTerms", "promoted", "promotedOmitted", "anchoredFileCount",
                "servedResolutions", "unnamedSubjects");
        assertThat(payload.get("servedResolutions")).as("counted before the budget trims `promoted`")
                .isEqualTo(Map.of("UNIQUE", 3, "CANDIDATES", 0));
    }

    @Test
    void anAstralEntryCostingExactlyTheBudgetFitsAndOneByteMoreIsOmittedAndReported() {
        // Cost = wireBytes(id) + 6 ("UNIQUE") + 1 + 1 (ranks 3 and 2) + 56 framing. "java.class:A" is 12 bytes and
        // each astral code point 12 more, so fifteen of them make 192 and the entry costs exactly 256.
        String fits = "java.class:A" + "\uD801\uDC00".repeat(15);
        String over = "java.class:AB" + "\uD801\uDC00".repeat(15);
        assertThat(HintQueryTerms.HINT_TERM_BUDGET).isEqualTo(256);

        for (String id : List.of(fits, over)) {
            List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"),
                    row(id, 3, "src/A.java"));
            Outcome outcome = apply(block, subjects(id), true);
            Served served = outcome.servedOutcome(outcome.promoted(), r -> true);
            Map<String, Object> payload = served.hintPayload(QUERY_REF, HintQueryTerms.HINT_TERM_BUDGET);
            if (id.equals(fits)) {
                assertThat(SubjectAnchorPromotion.movedWireCost(served.moved().get(0))).isEqualTo(256);
                assertThat(payload.get("promoted")).isEqualTo(List.of(Map.of(
                        "artifactId", fits, "resolution", "UNIQUE", "fromRank", 3, "toRank", 2)));
                assertThat(payload).doesNotContainKey("promotedOmitted");
            } else {
                assertThat(SubjectAnchorPromotion.movedWireCost(served.moved().get(0))).isEqualTo(257);
                assertThat(payload.get("promoted")).isEqualTo(List.of());
                assertThat(payload.get("promotedOmitted")).isEqualTo(1);
                assertThat(payload.get("servedResolutions")).isEqualTo(Map.of("UNIQUE", 1, "CANDIDATES", 0));
            }
        }
    }

    @Test
    void theEntryCostIsNeverBelowTheSerializedBytesOfTheEntryAndItsSeparator() throws Exception {
        // Measured against a real serializer rather than restating the constant: the first version allowed a
        // flat 48 and a 200-byte id with multi-digit ranks cost more on the wire than the budget charged.
        com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
        List<Moved> shapes = List.of(
                new Moved("java.class:" + "x".repeat(189), Resolution.UNIQUE, 2, 1),
                new Moved("java.class:" + "y".repeat(40), Resolution.CANDIDATES, 1234, 56),
                new Moved("java.method:com.e.\"Q\"#run\t\u00e9", Resolution.UNIQUE, 10, 9),
                // round 2: a supplementary-plane id, which the served mapper escapes per surrogate
                new Moved("java.class:A" + "\uD801\uDC00".repeat(45), Resolution.UNIQUE, 2, 1));
        for (Moved m : shapes) {
            Map<String, Object> entry = new java.util.LinkedHashMap<>();
            entry.put("artifactId", m.artifactId());
            entry.put("resolution", m.resolution().name());
            entry.put("fromRank", m.fromRank());
            entry.put("toRank", m.toRank());
            int serialized = json.writeValueAsBytes(entry).length + 1; // plus the separating comma
            assertThat(SubjectAnchorPromotion.movedWireCost(m)).as(m.artifactId()).isEqualTo(serialized);
        }
    }

    @Test
    void servedResolutionsCountsAnUnmovedCandidatesAnchorThatPromotedOmits() {
        // A leads already (a CANDIDATES anchor at index 0); B moves from 3 to 2. `promoted` lists only B, so it
        // alone would read "all UNIQUE"; the served counts say otherwise.
        List<RankedResult> block = List.of(row("A", 1, "src/A.java"), row("m1", 2, "src/M1.java"),
                row("B", 3, "src/B.java"));
        SubjectSeedResult subjects = new SubjectSeedResult(List.of(
                new ResolvedSubject("A", "java.class", "A", Confidence.EXACT, Resolution.CANDIDATES),
                new ResolvedSubject("B", "java.class", "B", Confidence.EXACT, Resolution.UNIQUE)), List.of());
        Outcome outcome = apply(block, subjects, true);
        Served served = outcome.servedOutcome(outcome.promoted(), r -> true);

        Map<String, Object> payload = served.hintPayload(QUERY_REF, HintQueryTerms.HINT_TERM_BUDGET);

        assertThat(payload.get("promoted")).isEqualTo(List.of(Map.of(
                "artifactId", "B", "resolution", "UNIQUE", "fromRank", 3, "toRank", 2)));
        assertThat(payload.get("servedResolutions")).isEqualTo(Map.of("UNIQUE", 1, "CANDIDATES", 1));
    }

    @Test
    void aNotAppliedPayloadCarriesNoResolutionCounts() {
        Outcome outcome = apply(fiveRowBlockWithAnchorAtFour(), subjects("A"), false);
        Served served = outcome.servedOutcome(outcome.promoted(), r -> true);
        assertThat(served.hintPayload(QUERY_REF, HintQueryTerms.HINT_TERM_BUDGET)).doesNotContainKey("servedResolutions");
        assertThat(served.servedResolutions()).isEmpty();
    }

    @Test
    void anUnfittedPayloadCarriesNoOmissionKey() {
        Outcome outcome = apply(fiveRowBlockWithAnchorAtFour(), subjects("A"), true);
        Served served = outcome.servedOutcome(outcome.promoted(), r -> true);

        assertThat(served.hintPayload(QUERY_REF, HintQueryTerms.HINT_TERM_BUDGET)).doesNotContainKey("promotedOmitted");
    }

    // ------------------------------------------------------------------ feature 483: named type subjects only

    @Test
    void unnamedSubjectWhenNoSubjectIsANamedType_483() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"),
                row("java.enum_constant:Token.Type#COMMENT", 2, "src/Token.java"),
                row("java.class:Lexer", 3, "src/Lexer.java"));
        SubjectSeedResult subjects = of(
                typed("java.enum_constant:Token.Type#COMMENT", "java.enum_constant", "COMMENT"),
                typed("java.class:Lexer", "java.class", "Lexer"));

        Outcome outcome = applyFor("comment line breaks COMMENT parsing in the lexer", block, subjects);

        assertThat(outcome.stepReason()).isEqualTo(Reason.UNNAMED_SUBJECT);
        assertThat(outcome.promoted()).isSameAs(block);
        assertThat(outcome.unpromoted()).isSameAs(block);
        assertThat(outcome.anchors()).isEmpty();
        assertThat(outcome.anchoredFileCount()).isZero();
        assertThat(outcome.unnamedSubjects()).isEqualTo(2);
    }

    @Test
    void noSubjectWinsOverUnnamedSubjectAndUnnamedSubjectWinsOverNoAnchorRow_483() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"));

        assertThat(applyFor("lost Lexer", block, of()).stepReason()).isEqualTo(Reason.NO_SUBJECT);
        assertThat(applyFor("lost Lexer", block, null).stepReason()).isEqualTo(Reason.NO_SUBJECT);
        // The subject has no row in the block AND is unnamed: the earlier rung wins.
        assertThat(applyFor("lost lexer", block, of(typed("java.class:Lexer", "java.class", "Lexer")))
                .stepReason()).isEqualTo(Reason.UNNAMED_SUBJECT);
        // Named but rowless: the next rung.
        assertThat(applyFor("lost Lexer", block, of(typed("java.class:Lexer", "java.class", "Lexer")))
                .stepReason()).isEqualTo(Reason.NO_ANCHOR_ROW);
        assertThat(applyFor("lost lexer", block, of(typed("java.class:Lexer", "java.class", "Lexer")), false)
                .stepReason()).as("subjectSeed off still wins first").isEqualTo(Reason.SUBJECT_SEED_OFF);
    }

    @Test
    void onlyTheNamedTypesRowsMoveWhenNamedAndUnnamedSubjectsMix_483() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"),
                row("java.field:Job#jobName", 3, "src/Job.java"), row("java.class:Parser", 4, "src/Parser.java"),
                row("java.class:Lexer", 5, "src/Lexer.java"));
        SubjectSeedResult subjects = of(typed("java.field:Job#jobName", "java.field", "jobName"),
                typed("java.class:Parser", "java.class", "Parser"),
                typed("java.class:Lexer", "java.class", "Lexer"));

        Outcome outcome = applyFor("jobName lost in Parser", block, subjects);

        assertThat(outcome.stepReason()).isNull();
        assertThat(outcome.anchors()).extracting(a -> a.artifactId()).containsExactly("java.class:Parser");
        assertThat(ids(outcome.promoted())).containsExactly("m1", "java.class:Parser", "m2",
                "java.field:Job#jobName", "java.class:Lexer");
        assertThat(outcome.anchoredFileCount()).isEqualTo(1);
        assertThat(outcome.unnamedSubjects()).isEqualTo(2);
        Served served = outcome.servedOutcome(outcome.promoted(), r -> true);
        assertThat(served.applied()).isTrue();
        assertThat(served.unnamedSubjects()).isEqualTo(2);
        assertThat(served.anchoredIds()).containsExactly("java.class:Parser");
        assertThat(served.hintPayload(QUERY_REF, HintQueryTerms.HINT_TERM_BUDGET).get("unnamedSubjects"))
                .isEqualTo(2);
    }

    @Test
    void a481CapExceededQueryNowAppliesBecauseOnlyTheNamedTypeCounts_483() {
        // Four member subjects in four files plus one named type: 481 counted five files and declined.
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"),
                row("java.field:A#jobName", 2, "src/A.java"), row("java.field:B#jobName", 3, "src/B.java"),
                row("java.field:C#jobName", 4, "src/C.java"), row("java.field:D#jobName", 5, "src/D.java"),
                row("java.class:JobRunner", 6, "src/JobRunner.java"));
        SubjectSeedResult subjects = of(typed("java.field:A#jobName", "java.field", "jobName"),
                typed("java.field:B#jobName", "java.field", "jobName"),
                typed("java.field:C#jobName", "java.field", "jobName"),
                typed("java.field:D#jobName", "java.field", "jobName"),
                typed("java.class:JobRunner", "java.class", "JobRunner"));
        String query = "jobName is null in JobRunner";
        // Precondition: the 481 rule (every subject anchors) declines on the cap.
        SubjectSeedResult asIf481 = of(subjects.subjects().stream()
                .map(s -> typed(s.artifactId(), "java.class", s.name())).toArray(ResolvedSubject[]::new));
        assertThat(applyFor(query, block, asIf481).stepReason()).isEqualTo(Reason.ANCHOR_CAP_EXCEEDED);

        Outcome outcome = applyFor(query, block, subjects);

        assertThat(outcome.stepReason()).isNull();
        assertThat(outcome.anchoredFileCount()).isEqualTo(1);
        assertThat(ids(outcome.promoted())).containsExactly("m1", "java.class:JobRunner", "java.field:A#jobName",
                "java.field:B#jobName", "java.field:C#jobName", "java.field:D#jobName");
    }

    @Test
    void theCapIsCountedOverNamedAnchorsOnly_483() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"),
                row("java.class:A", 3, "src/A.java"), row("java.class:B", 4, "src/B.java"),
                row("java.class:C", 5, "src/C.java"), row("java.class:D", 6, "src/D.java"));
        SubjectSeedResult subjects = of(typed("java.class:A", "java.class", "A"),
                typed("java.class:B", "java.class", "B"), typed("java.class:C", "java.class", "C"),
                typed("java.class:D", "java.class", "D"));

        Outcome four = applyFor("lost A B C D", block, subjects);
        Outcome three = applyFor("lost A B C d", block, subjects);

        assertThat(four.stepReason()).isEqualTo(Reason.ANCHOR_CAP_EXCEEDED);
        assertThat(four.anchoredFileCount()).isEqualTo(4);
        assertThat(three.stepReason()).isNull();
        assertThat(three.anchoredFileCount()).isEqualTo(3);
        Served capped = four.servedOutcome(block, r -> true);
        assertThat(capped.hintPayload(QUERY_REF, HintQueryTerms.HINT_TERM_BUDGET)).containsExactly(
                Map.entry("queryTerms", List.of("lost", "orchestrator")),
                Map.entry("reason", "anchor_cap_exceeded"),
                Map.entry("anchoredFileCount", 4),
                Map.entry("cap", 3));
    }

    @Test
    void alreadyLeadingIsDecidedOverTheNamedSubset_483() {
        // The named type is directly behind the leading row; an unnamed subject's row sits further down.
        // Over every subject the step would move the unnamed row; over the named subset nothing moves.
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("java.class:Parser", 2, "src/P.java"),
                row("m2", 3, "src/M2.java"), row("java.method:Lexer#next", 4, "src/L.java"));
        SubjectSeedResult subjects = of(typed("java.class:Parser", "java.class", "Parser"),
                typed("java.method:Lexer#next", "java.method", "next"));

        Outcome outcome = applyFor("next token lost by Parser", block, subjects);

        assertThat(outcome.stepReason()).isEqualTo(Reason.ALREADY_LEADING);
        assertThat(outcome.anchors()).extracting(a -> a.artifactId()).containsExactly("java.class:Parser");
        assertThat(outcome.promoted()).isSameAs(block);
    }

    @Test
    void withoutArtifactsAndWithdrawnKeepTheNamedOnlyAnchors_483() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("deep", 2, "src/Deep.java"),
                row("java.field:Job#jobName", 3, "src/Job.java"), row("java.class:Parser", 4, "src/Parser.java"));
        SubjectSeedResult subjects = of(typed("java.field:Job#jobName", "java.field", "jobName"),
                typed("java.class:Parser", "java.class", "Parser"));
        Outcome outcome = applyFor("jobName lost in Parser", block, subjects);

        Outcome stripped = outcome.withoutArtifacts(Set.of("deep"));
        Outcome withdrawn = outcome.withdrawn();

        assertThat(ids(stripped.promoted())).containsExactly("m1", "java.class:Parser", "java.field:Job#jobName");
        assertThat(stripped.anchors()).extracting(a -> a.artifactId()).containsExactly("java.class:Parser");
        assertThat(stripped.unnamedSubjects()).isEqualTo(1);
        assertThat(withdrawn.anchors()).extracting(a -> a.artifactId()).containsExactly("java.class:Parser");
        assertThat(withdrawn.unnamedSubjects()).isEqualTo(1);
        assertThat(withdrawn.stepReason()).isEqualTo(Reason.NO_SERVED_CHANGE);
    }

    @Test
    void theUnnamedSubjectHintCarriesTheCountAndOtherReasonsDoNot_483() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("java.class:Lexer", 2, "src/L.java"),
                row("java.class:Parser", 3, "src/P.java"));
        SubjectSeedResult two = of(typed("java.class:Lexer", "java.class", "Lexer"),
                typed("java.method:Lexer#next", "java.method", "next"));

        Served unnamed = applyFor("next lexer", block, two).servedOutcome(block, r -> true);
        Served noRow = applyFor("lost Absent", block, of(typed("java.class:Absent", "java.class", "Absent")))
                .servedOutcome(block, r -> true);
        Served leading = applyFor("lost Lexer", block, two).servedOutcome(block, r -> true);
        Served seedOff = applyFor("lost Lexer", block, two, false).servedOutcome(block, r -> true);

        assertThat(unnamed.reason()).isEqualTo(Reason.UNNAMED_SUBJECT);
        assertThat(unnamed.hintPayload(QUERY_REF, HintQueryTerms.HINT_TERM_BUDGET)).containsExactly(
                Map.entry("queryTerms", List.of("lost", "orchestrator")),
                Map.entry("reason", "unnamed_subject"),
                Map.entry("unnamedSubjects", 2));
        assertThat(unnamed.message()).isEqualTo("Subject-anchor promotion did not apply: unnamed_subject "
                + "(2 resolved subject(s), none a type named in the query).");
        assertThat(unnamed.anchoredIds()).isEmpty();
        for (Served other : List.of(noRow, leading, seedOff)) {
            assertThat(other.applied()).isFalse();
            assertThat(other.hintPayload(QUERY_REF, HintQueryTerms.HINT_TERM_BUDGET))
                    .as(other.reason().code()).doesNotContainKey("unnamedSubjects");
            assertThat(other.anchoredIds()).isEmpty();
        }
        assertThat(leading.reason()).isEqualTo(Reason.ALREADY_LEADING);
        assertThat(noRow.hintPayload(QUERY_REF, HintQueryTerms.HINT_TERM_BUDGET)).containsExactly(
                Map.entry("queryTerms", List.of("lost", "orchestrator")),
                Map.entry("reason", "no_anchor_row"));
    }

    @Test
    void theAnchoredIdsOfAnAppliedOutcomeAreSortedAndAreTheNamedAnchorsInTheBlock_483() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"),
                row("java.class:Zeta", 3, "src/Z.java"), row("java.class:Alpha", 4, "src/A.java"));
        SubjectSeedResult subjects = of(typed("java.class:Zeta", "java.class", "Zeta"),
                typed("java.class:Alpha", "java.class", "Alpha"),
                typed("java.class:Absent", "java.class", "Absent"));

        Outcome outcome = applyFor("Zeta Alpha Absent", block, subjects);
        Served served = outcome.servedOutcome(outcome.promoted(), r -> true);

        assertThat(served.applied()).isTrue();
        assertThat(served.anchoredIds()).containsExactly("java.class:Alpha", "java.class:Zeta");
        assertThat(served.unnamedSubjects()).isZero();
    }

    @Test
    void theReasonEnumIsTheClosedOrderedReasonList_483() {
        assertThat(java.util.Arrays.stream(Reason.values()).map(Reason::code).toList())
                .containsExactlyElementsOf(SearchDiagnosticCodes.SUBJECT_ANCHOR_NOT_APPLIED_REASONS);
        assertThat(Reason.values()[2]).isEqualTo(Reason.UNNAMED_SUBJECT);
    }

    // ------------------------------------------------------------------ fixtures

    // ------------------------------------------------------------------ feature 473: withoutArtifacts (D4)

    @Test
    void withoutArtifactsOfAnEmptySetIsTheSameOutcome() {
        Outcome outcome = apply(fiveRowBlockWithAnchorAtFour(), subjects("A"), true);

        assertThat(outcome.withoutArtifacts(Set.of())).isSameAs(outcome);
    }

    @Test
    void withoutArtifactsStripsTheReferenceAndReDerivesTheArrangement() {
        Outcome outcome = apply(fiveRowBlockWithAnchorAtFour(), subjects("A"), true);

        Outcome stripped = outcome.withoutArtifacts(Set.of("m3"));

        assertThat(ids(stripped.promoted())).containsExactly("m1", "A", "m2", "m4");
        assertThat(stripped.promoted()).extracting(RankedResult::rank).containsExactly(1, 2, 3, 4);
        assertThat(ids(stripped.unpromoted())).containsExactly("m1", "m2", "A", "m4");
        assertThat(stripped.unpromoted()).extracting(RankedResult::rank).containsExactly(1, 2, 3, 4);
        assertThat(stripped.anchors()).isEqualTo(outcome.anchors());
        assertThat(stripped.anchoredFileCount()).isEqualTo(outcome.anchoredFileCount());
        assertThat(stripped.stepReason()).isEqualTo(outcome.stepReason());
        // The source outcome is untouched.
        assertThat(ids(outcome.promoted())).containsExactly("m1", "A", "m2", "m3", "m4");
    }

    @Test
    void takingTheLeadingRowMakesTheNextRowLeadNotTheAnchor() {
        // Feature 481 (FR-002, plan D3). Stripping the arranged list would give [A, m2, m3, m4] and change
        // the first row; the arrangement is re-derived over what remains.
        Outcome outcome = apply(fiveRowBlockWithAnchorAtFour(), subjects("A"), true);

        Outcome stripped = outcome.withoutArtifacts(Set.of("m1"));

        assertThat(ids(stripped.unpromoted())).containsExactly("m2", "m3", "A", "m4");
        assertThat(ids(stripped.promoted())).containsExactly("m2", "A", "m3", "m4");
        assertThat(stripped.promoted()).extracting(RankedResult::rank).containsExactly(1, 2, 3, 4);
        assertThat(stripped.stepReason()).isNull();
    }

    @Test
    void aWithdrawnMoveIsTheUnpromotedBlockReportedAsNoServedChange() {
        // Diff gate r2: the read model takes a move back when its own appendix would undo it.
        List<RankedResult> block = fiveRowBlockWithAnchorAtFour();
        Outcome moved = apply(block, subjects("A"), true);
        assertThat(moved.movedAtStep()).isTrue();

        Outcome withdrawn = moved.withdrawn();

        assertThat(withdrawn.promoted()).isSameAs(block);
        assertThat(withdrawn.unpromoted()).isSameAs(block);
        assertThat(withdrawn.stepReason()).isEqualTo(Reason.NO_SERVED_CHANGE);
        assertThat(withdrawn.anchors()).isEqualTo(moved.anchors());
        assertThat(withdrawn.anchoredFileCount()).isEqualTo(moved.anchoredFileCount());
        Served served = withdrawn.servedOutcome(block, r -> true);
        assertThat(served.applied()).isFalse();
        assertThat(served.reason()).isEqualTo(Reason.NO_SERVED_CHANGE);
        // A withdrawn outcome stays withdrawn when the control-off appendix then takes rows.
        assertThat(withdrawn.withoutArtifacts(Set.of("m2")).stepReason()).isEqualTo(Reason.NO_SERVED_CHANGE);
        assertThat(ids(withdrawn.withoutArtifacts(Set.of("m2")).promoted())).containsExactly("m1", "m3", "A", "m4");
    }

    @Test
    void takingTheRowBetweenMakesTheMoveMootAndKeepsTheNothingMovedIdentity() {
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"),
                row("A", 3, "src/A.java"));
        Outcome outcome = apply(block, subjects("A"), true);
        assertThat(outcome.movedAtStep()).isTrue();

        Outcome stripped = outcome.withoutArtifacts(Set.of("m2"));

        assertThat(ids(stripped.promoted())).containsExactly("m1", "A");
        assertThat(stripped.promoted()).isSameAs(stripped.unpromoted());
        assertThat(stripped.stepReason()).isEqualTo(Reason.NO_SERVED_CHANGE);
    }

    @Test
    void withoutArtifactsKeepsTheNothingMovedIdentity() {
        // When nothing moved, `promoted` IS `unpromoted`; the copy must keep that, or a caller comparing
        // the two would see a move that never happened.
        List<RankedResult> block = List.of(row("A", 1, "src/A.java"), row("m1", 2, "src/M1.java"),
                row("m2", 3, "src/M2.java"));
        Outcome outcome = apply(block, subjects("A"), true);
        assertThat(outcome.promoted()).isSameAs(outcome.unpromoted());

        Outcome stripped = outcome.withoutArtifacts(Set.of("m2"));

        assertThat(stripped.promoted()).isSameAs(stripped.unpromoted());
        assertThat(ids(stripped.promoted())).containsExactly("A", "m1");
    }

    @Test
    void aPromotionAloneNeverMakesTheAnchorApplied() {
        // Feature 473 (FR-007, mutant 9). The anchor A moves past `deep` at the step. The graph appendix
        // then promotes `deep`, so its lexical copy leaves the served projection and the move is moot. The
        // comparison reference must lose `deep` too. If only the served side did, the id sequences would
        // differ and the step would claim a move that did not change what the agent sees.
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("deep", 2, "src/Deep.java"),
                row("A", 3, "src/A.java"));
        Outcome outcome = apply(block, subjects("A"), true);
        assertThat(outcome.movedAtStep()).isTrue();

        Outcome stripped = outcome.withoutArtifacts(Set.of("deep"));
        List<RankedResult> servedLexical = filtered(stripped.promoted(), r -> true);
        Served served = stripped.servedOutcome(servedLexical, r -> true);

        assertThat(ids(servedLexical)).containsExactly("m1", "A");
        assertThat(served.applied()).isFalse();
        assertThat(served.reason()).isEqualTo(Reason.NO_SERVED_CHANGE);
        // Positive control: the un-stripped reference against the same served projection reports a move.
        assertThat(outcome.servedOutcome(servedLexical, r -> true).applied()).isTrue();
    }

    @Test
    void aTakenRowAheadOfTheAnchorLeavesTheReferenceFrameToo() {
        // The anchor's fromRank is its position in what control-off serves, which has lost `deep` as well.
        List<RankedResult> block = List.of(row("m1", 1, "src/M1.java"), row("deep", 2, "src/Deep.java"),
                row("m2", 3, "src/M2.java"), row("A", 4, "src/A.java"));
        Outcome stripped = apply(block, subjects("A"), true).withoutArtifacts(Set.of("deep"));

        Served served = stripped.servedOutcome(stripped.promoted(), r -> true);

        assertThat(ids(stripped.promoted())).containsExactly("m1", "A", "m2");
        assertThat(served.moved()).containsExactly(new Moved("A", Resolution.UNIQUE, 3, 2));
    }

    @Test
    void aMovedAnchorStillAppliesAfterAnUnrelatedRowIsStripped() {
        Outcome outcome = apply(fiveRowBlockWithAnchorAtFour(), subjects("A"), true)
                .withoutArtifacts(Set.of("m4"));
        List<RankedResult> servedLexical = filtered(outcome.promoted(), r -> true);

        Served served = outcome.servedOutcome(servedLexical, r -> true);

        assertThat(served.applied()).isTrue();
        assertThat(served.moved()).extracting(Moved::artifactId).containsExactly("A");
    }

    /**
     * The step with no removal pass: every row survives. The executed query names every subject (483), so
     * the tests written for 402 and 481 keep testing what they were written for.
     */
    private static Outcome apply(List<RankedResult> block, SubjectSeedResult subjects, boolean subjectSeedOn) {
        return SubjectAnchorPromotion.apply(block, subjects, subjectSeedOn, namingAll(subjects), row -> true);
    }

    private static Outcome apply(List<RankedResult> block, SubjectSeedResult subjects, boolean subjectSeedOn,
            Predicate<RankedResult> keep) {
        return SubjectAnchorPromotion.apply(block, subjects, subjectSeedOn, namingAll(subjects), keep);
    }

    private static Outcome applyFor(String executedQuery, List<RankedResult> block, SubjectSeedResult subjects) {
        return SubjectAnchorPromotion.apply(block, subjects, true, executedQuery, row -> true);
    }

    private static Outcome applyFor(String executedQuery, List<RankedResult> block, SubjectSeedResult subjects,
            boolean subjectSeedOn) {
        return SubjectAnchorPromotion.apply(block, subjects, subjectSeedOn, executedQuery, row -> true);
    }

    private static String namingAll(SubjectSeedResult subjects) {
        if (subjects == null) {
            return "lost orchestrator";
        }
        List<String> names = new ArrayList<>();
        for (ResolvedSubject subject : subjects.subjects()) {
            names.add(subject.name());
        }
        return "lost " + String.join(" ", names);
    }

    private static ResolvedSubject typed(String id, String kind, String name) {
        return new ResolvedSubject(id, kind, name, Confidence.EXACT, Resolution.UNIQUE);
    }

    private static SubjectSeedResult of(ResolvedSubject... subjects) {
        return new SubjectSeedResult(List.of(subjects), List.of());
    }

    private static List<RankedResult> fiveRowBlockWithAnchorAtFour() {
        return List.of(row("m1", 1, "src/M1.java"), row("m2", 2, "src/M2.java"), row("m3", 3, "src/M3.java"),
                row("A", 4, "src/A.java"), row("m4", 5, "src/M4.java"));
    }

    private static List<RankedResult> filtered(List<RankedResult> rows, Predicate<RankedResult> keep) {
        List<RankedResult> out = new ArrayList<>();
        for (RankedResult row : rows) {
            if (keep.test(row)) {
                out.add(row.withRank(out.size() + 1));
            }
        }
        return out;
    }

    private static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    private static RankedResult row(String id, int rank, String path) {
        return phased(id, rank, MatchPhase.BM25, path);
    }

    private static RankedResult phased(String id, int rank, MatchPhase phase, String path) {
        return new RankedResult(id, id, id, "com.example." + id, phase, rank, 1.0 / rank, List.of("bodyText"),
                path, true, "", Confidence.HEURISTIC, List.of(), "java.class", null, null, null, null, null,
                List.of(), 0);
    }

    private static RankedResult located(String id, int rank, String path) {
        return new RankedResult(id, id, id, "com.example." + id, MatchPhase.BM25, rank, 1.0 / rank,
                List.of("bodyText"), "legacy/" + id + ".java", true, "", Confidence.HEURISTIC, List.of(),
                "java.class", null, null,
                new SourceLocation(path, null, null, RangePrecision.FILE_ONLY, CoordinateSource.PRIMARY_EVIDENCE),
                null, null, List.of(), 0);
    }

    private static SubjectSeedResult subjects(String... ids) {
        List<ResolvedSubject> list = new ArrayList<>();
        for (String id : ids) {
            list.add(new ResolvedSubject(id, "java.class", id, Confidence.EXACT, Resolution.UNIQUE));
        }
        return new SubjectSeedResult(list, List.of());
    }
}
