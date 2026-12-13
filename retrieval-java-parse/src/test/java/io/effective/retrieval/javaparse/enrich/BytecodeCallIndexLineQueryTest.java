package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 302 (FR-003/FR-005/FR-007, D1): the parallel line map and its two query methods, exercised
 * directly on the index so the range/staleness/absence branches are covered without going through a
 * compiled fixture.
 *
 * <p>The load-bearing property under test is FR-003: recording a line must NOT perturb the distinct-target
 * set that {@code resolveCallSite}'s ambiguity gate counts. {@link #recordingLinesDoesNotSplitTheDistinctTargetSet}
 * is the unit-level twin of the fixture-level anti-regression test.
 */
class BytecodeCallIndexLineQueryTest {

    private static final String CALLER = BytecodeCallIndex.callerKey("com.ex.Caller", "run", 1);
    private static final String PATH = "/out/com/ex/Caller.class";

    private static BytecodeCallIndex.Builder builder() {
        return new BytecodeCallIndex.Builder();
    }

    // ---------------------------------------------------------------------------------------------
    // FR-003 — the anti-regression, at unit level.
    // ---------------------------------------------------------------------------------------------

    @Test
    void recordingLinesDoesNotSplitTheDistinctTargetSet() {
        BytecodeCallIndex.Builder builder = builder();
        // ONE target invoked from THREE lines.
        builder.addCall(CALLER, PATH, false, "bar", 0, "com/ex/Api", "()V", 10);
        builder.addCall(CALLER, PATH, false, "bar", 0, "com/ex/Api", "()V", 20);
        builder.addCall(CALLER, PATH, false, "bar", 0, "com/ex/Api", "()V", 30);
        BytecodeCallIndex index = builder.build();

        // The ambiguity gate counts THIS set. If the line were part of target identity it would be 3.
        assertThat(index.bucket(CALLER, "bar", 0).orElseThrow().targets()).hasSize(1);
        // And the lines are still all recorded, in the parallel map.
        assertThat(index.linesFor(CALLER, "bar", 0)).containsExactly(10, 20, 30);
        // A window spanning all three still yields ONE distinct target.
        assertThat(index.bucketInRange(CALLER, "bar", 0, 10, 30).orElseThrow().targets()).hasSize(1);
    }

    @Test
    void invokesWithoutALineAreAbsentFromTheLineMapButPresentInTheBucket() {
        BytecodeCallIndex.Builder builder = builder();
        builder.addCall(CALLER, PATH, false, "bar", 0, "com/ex/Api", "()V", null);
        BytecodeCallIndex index = builder.build();

        assertThat(index.bucket(CALLER, "bar", 0).orElseThrow().targets()).hasSize(1);
        assertThat(index.linesFor(CALLER, "bar", 0)).isEmpty();
        assertThat(index.bucketInRange(CALLER, "bar", 0, 1, 1000)).isEmpty();
    }

    @Test
    void nonPositiveRecordedLinesAreTreatedAsAbsent() {
        BytecodeCallIndex.Builder builder = builder();
        builder.addCall(CALLER, PATH, false, "bar", 0, "com/ex/Api", "()V", 0);
        BytecodeCallIndex index = builder.build();

        assertThat(index.linesFor(CALLER, "bar", 0)).isEmpty();
        assertThat(index.bucket(CALLER, "bar", 0).orElseThrow().targets()).hasSize(1);
    }

    // ---------------------------------------------------------------------------------------------
    // FR-005 — bucketInRange window semantics.
    // ---------------------------------------------------------------------------------------------

    @Test
    void windowSelectsOnlyTheTargetsInvokedInsideIt() {
        BytecodeCallIndex.Builder builder = builder();
        builder.addCall(CALLER, PATH, false, "foo", 1, "com/ex/Api", "(Ljava/lang/String;)V", 10);
        builder.addCall(CALLER, PATH, false, "foo", 1, "com/ex/Api", "(Ljava/lang/Integer;)V", 20);
        BytecodeCallIndex index = builder.build();

        // Whole bucket is ambiguous...
        assertThat(index.bucket(CALLER, "foo", 1).orElseThrow().targets()).hasSize(2);
        // ...but each line window names exactly one.
        assertThat(index.bucketInRange(CALLER, "foo", 1, 10, 10).orElseThrow().targets())
                .containsExactly(new BytecodeCallIndex.ResolvedTarget("com.ex.Api", "(Ljava/lang/String;)V"));
        assertThat(index.bucketInRange(CALLER, "foo", 1, 20, 20).orElseThrow().targets())
                .containsExactly(new BytecodeCallIndex.ResolvedTarget("com.ex.Api", "(Ljava/lang/Integer;)V"));
        // A window covering both is back to ambiguous — honest, not a guess.
        assertThat(index.bucketInRange(CALLER, "foo", 1, 10, 20).orElseThrow().targets()).hasSize(2);
    }

    @Test
    void windowBoundariesAreInclusive() {
        BytecodeCallIndex.Builder builder = builder();
        builder.addCall(CALLER, PATH, false, "bar", 0, "com/ex/Api", "()V", 10);
        BytecodeCallIndex index = builder.build();

        assertThat(index.bucketInRange(CALLER, "bar", 0, 10, 10)).isPresent();
        assertThat(index.bucketInRange(CALLER, "bar", 0, 5, 10)).isPresent();
        assertThat(index.bucketInRange(CALLER, "bar", 0, 10, 15)).isPresent();
        assertThat(index.bucketInRange(CALLER, "bar", 0, 11, 15)).isEmpty();
        assertThat(index.bucketInRange(CALLER, "bar", 0, 5, 9)).isEmpty();
    }

    @Test
    void malformedWindowMatchesNothingWithoutThrowing() {
        BytecodeCallIndex.Builder builder = builder();
        builder.addCall(CALLER, PATH, false, "bar", 0, "com/ex/Api", "()V", 10);
        BytecodeCallIndex index = builder.build();

        assertThat(index.bucketInRange(CALLER, "bar", 0, 15, 5)).isEmpty();  // inverted
        assertThat(index.bucketInRange(CALLER, "bar", 0, 0, 20)).isEmpty();  // non-positive begin
        assertThat(index.bucketInRange(CALLER, "bar", 0, -5, -1)).isEmpty();
    }

    @Test
    void unknownCallerAndUnknownSignatureYieldEmpty() {
        BytecodeCallIndex.Builder builder = builder();
        builder.addCall(CALLER, PATH, false, "bar", 0, "com/ex/Api", "()V", 10);
        BytecodeCallIndex index = builder.build();

        assertThat(index.bucketInRange("com.ex.Nope#run#0", "bar", 0, 1, 100)).isEmpty();
        assertThat(index.bucketInRange(CALLER, "absent", 0, 1, 100)).isEmpty();
        assertThat(index.linesFor("com.ex.Nope#run#0", "bar", 0)).isEmpty();
        assertThat(index.linesFor(CALLER, "absent", 0)).isEmpty();
    }

    @Test
    void emptyIndexAnswersBothQueriesWithoutThrowing() {
        BytecodeCallIndex index = BytecodeCallIndex.empty();

        assertThat(index.bucketInRange(CALLER, "bar", 0, 1, 100)).isEmpty();
        assertThat(index.linesFor(CALLER, "bar", 0)).isEmpty();
    }

    // ---------------------------------------------------------------------------------------------
    // FR-013 — staleness precedes any line logic: source wins over stale bytecode.
    // ---------------------------------------------------------------------------------------------

    @Test
    void linesForIsEmptyForAStaleCallerSoTheBroadLaneNeverAnchorsOnStaleBytecode() {
        BytecodeCallIndex.Builder builder = builder();
        builder.addCall(CALLER, PATH, true, "bar", 0, "com/ex/Api", "()V", 10);
        BytecodeCallIndex index = builder.build();

        assertThat(index.linesFor(CALLER, "bar", 0)).isEmpty();
    }

    @Test
    void bucketInRangeCarriesTheStaleFlagThroughForTheCallerToDecide() {
        // Unlike linesFor, bucketInRange REPORTS staleness rather than filtering it, mirroring bucket(..)
        // — the enricher applies the stale gate before it ever consults a range.
        BytecodeCallIndex.Builder builder = builder();
        builder.addCall(CALLER, PATH, true, "bar", 0, "com/ex/Api", "()V", 10);
        BytecodeCallIndex index = builder.build();

        Optional<BytecodeCallIndex.Bucket> ranged = index.bucketInRange(CALLER, "bar", 0, 10, 10);
        assertThat(ranged).isPresent();
        assertThat(ranged.orElseThrow().stale()).isTrue();
        assertThat(ranged.orElseThrow().bytecodePath()).isEqualTo(PATH);
    }

    // ---------------------------------------------------------------------------------------------
    // FR-011 — deterministic ordering, so minted edge ids are stable across re-indexes.
    // ---------------------------------------------------------------------------------------------

    @Test
    void linesAreReturnedAscendingAndDistinctRegardlessOfInsertionOrder() {
        BytecodeCallIndex.Builder builder = builder();
        builder.addCall(CALLER, PATH, false, "bar", 0, "com/ex/Api", "()V", 30);
        builder.addCall(CALLER, PATH, false, "bar", 0, "com/ex/Api", "()V", 10);
        builder.addCall(CALLER, PATH, false, "bar", 0, "com/ex/Api", "()V", 20);
        builder.addCall(CALLER, PATH, false, "bar", 0, "com/ex/Api", "()V", 10);
        BytecodeCallIndex index = builder.build();

        assertThat(index.linesFor(CALLER, "bar", 0)).containsExactly(10, 20, 30);
    }

    @Test
    void differentSignaturesKeepSeparateLineRecords() {
        BytecodeCallIndex.Builder builder = builder();
        builder.addCall(CALLER, PATH, false, "bar", 0, "com/ex/Api", "()V", 10);
        builder.addCall(CALLER, PATH, false, "baz", 0, "com/ex/Api", "()V", 20);
        BytecodeCallIndex index = builder.build();

        assertThat(index.linesFor(CALLER, "bar", 0)).containsExactly(10);
        assertThat(index.linesFor(CALLER, "baz", 0)).containsExactly(20);
        assertThat(index.bucketInRange(CALLER, "bar", 0, 20, 20)).isEmpty();
    }

    @Test
    void theNoLineOverloadStillRecordsTheTargetForTheUnchangedPath() {
        // The pre-302 addCall signature is retained and delegates with no line.
        BytecodeCallIndex.Builder builder = builder();
        builder.addCall(CALLER, PATH, false, "bar", 0, "com/ex/Api", "()V");
        BytecodeCallIndex index = builder.build();

        assertThat(index.bucket(CALLER, "bar", 0).orElseThrow().targets()).hasSize(1);
        assertThat(index.linesFor(CALLER, "bar", 0)).isEmpty();
    }
}
