package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.spi.CallSiteQuery;
import io.effective.retrieval.javaparse.spi.CallTargetFacts;
import io.effective.retrieval.javaparse.spi.CallerQuery;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 302: call-site line anchoring. The ASM lane retains the {@code LineNumberTable} and uses the
 * compiler-attributed line of each invoke to break the ambiguity ties {@code resolveCallSite} previously
 * had to abstain on — by CONTAINMENT inside the querying call node's source range, never by equality, and
 * always unique-or-abstain.
 *
 * <p>Fixtures are written as MULTI-LINE sources (unlike the pre-302 single-line fixtures) because the
 * whole behavior under test is which source line an invoke is attributed to.
 */
class AsmCallSiteLineAnchoringTest {

    /** Two same-arity overloads, so a caller invoking both produces a >1-distinct-target bucket. */
    private static final BytecodeFixtures.Source API = new BytecodeFixtures.Source(
            "com.ex.Api",
            """
            package com.ex;
            import java.nio.file.Path;
            public class Api {
                public void foo(String s) {}
                public void foo(Path p) {}
                public void bar() {}
            }
            """);

    /** `a.foo(s)` on line 5 and `a.foo(p)` on line 6 — one bucket, two targets, two DIFFERENT lines. */
    private static final BytecodeFixtures.Source TWO_LINE_CALLER = new BytecodeFixtures.Source(
            "com.ex.TwoLineCaller",
            """
            package com.ex;
            import java.nio.file.Path;
            public class TwoLineCaller {
                void run(Api a, String s, Path p) {
                    a.foo(s);
                    a.foo(p);
                }
            }
            """);

    /** Both overloads invoked on ONE line — the line cannot decide. */
    private static final BytecodeFixtures.Source SAME_LINE_CALLER = new BytecodeFixtures.Source(
            "com.ex.SameLineCaller",
            """
            package com.ex;
            import java.nio.file.Path;
            public class SameLineCaller {
                void run(Api a, String s, Path p) {
                    a.foo(s); a.foo(p);
                }
            }
            """);

    /** ONE target invoked from THREE lines — the FR-003 anti-regression shape. */
    private static final BytecodeFixtures.Source REPEATED_CALLER = new BytecodeFixtures.Source(
            "com.ex.RepeatedCaller",
            """
            package com.ex;
            public class RepeatedCaller {
                void run(Api a) {
                    a.bar();
                    a.bar();
                    a.bar();
                }
            }
            """);

    private static final List<BytecodeFixtures.Source> ALL =
            List.of(API, TWO_LINE_CALLER, SAME_LINE_CALLER, REPEATED_CALLER);

    private List<Diagnostic> sink;

    private AsmBytecodeEnricher enricher(Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), ALL);
        sink = new ArrayList<>();
        return AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, sink));
    }

    private AsmBytecodeEnricher enricherWithoutDebugInfo(Path dir) throws IOException {
        BytecodeFixtures.compileWithOptions(dir, dir.resolve("target/classes"), ALL, List.of("-g:none"));
        sink = new ArrayList<>();
        return AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, sink));
    }

    private Map<String, Object> onlyAmbiguityDetails() {
        List<Diagnostic> ambiguous = BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.CALL_AMBIGUOUS);
        assertThat(ambiguous).hasSize(1);
        return ambiguous.get(0).details();
    }

    // ---------------------------------------------------------------------------------------------
    // US1 AS-1 — the feature's whole point: two targets on two lines each resolve to their own target.
    // ---------------------------------------------------------------------------------------------

    @Test
    void twoOverloadsOnDifferentLinesEachResolveToTheirOwnTarget(@TempDir Path dir) throws IOException {
        AsmBytecodeEnricher enricher = enricher(dir);

        // `a.foo(s)` sits on source line 5, `a.foo(p)` on line 6 (see TWO_LINE_CALLER).
        Optional<CallTargetFacts> atLine5 = enricher.resolveCallSite(new CallSiteQuery(
                "com.ex.TwoLineCaller", "run", 3, "foo", 1, new CallSiteQuery.Range(5, 5)));
        Optional<CallTargetFacts> atLine6 = enricher.resolveCallSite(new CallSiteQuery(
                "com.ex.TwoLineCaller", "run", 3, "foo", 1, new CallSiteQuery.Range(6, 6)));

        assertThat(atLine5).isPresent();
        assertThat(atLine5.orElseThrow().declaringTypeFqn()).isEqualTo("com.ex.Api");
        assertThat(atLine5.orElseThrow().descriptor()).isEqualTo("(Ljava/lang/String;)V");
        assertThat(atLine6).isPresent();
        assertThat(atLine6.orElseThrow().declaringTypeFqn()).isEqualTo("com.ex.Api");
        assertThat(atLine6.orElseThrow().descriptor()).isEqualTo("(Ljava/nio/file/Path;)V");
        // Both resolved, so neither emitted an ambiguity diagnostic.
        assertThat(BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.CALL_AMBIGUOUS)).isEmpty();
    }

    @Test
    void withoutARangeTheSameBucketIsStillAmbiguous(@TempDir Path dir) throws IOException {
        // The pre-302 query form must behave exactly as it did: the bucket has two distinct targets.
        Optional<CallTargetFacts> facts = enricher(dir)
                .resolveCallSite(new CallSiteQuery("com.ex.TwoLineCaller", "run", 3, "foo", 1));

        assertThat(facts).isEmpty();
        assertThat(onlyAmbiguityDetails())
                .containsEntry("caller", "com.ex.TwoLineCaller#run#3")
                .containsEntry("callee", "foo/1")
                .containsEntry("distinctTargets", 2)
                .containsEntry(JavaParseDiagnosticCodes.LINE_ANCHORING,
                        JavaParseDiagnosticCodes.LINE_ANCHORING_NO_QUERY_POSITION);
    }

    // ---------------------------------------------------------------------------------------------
    // US1 AS-4 — containment, not equality. A chained call's node starts BEFORE its attributed line.
    // ---------------------------------------------------------------------------------------------

    @Test
    void multiLineRangeResolvesAnInvokeAttributedAfterTheNodesFirstLine(@TempDir Path dir) throws IOException {
        AsmBytecodeEnricher enricher = enricher(dir);

        // A range spanning lines 4-5 contains only the line-5 invoke; the node "begins" at line 4, so an
        // equality rule against the begin line would find nothing and fall back to ambiguity.
        Optional<CallTargetFacts> facts = enricher.resolveCallSite(new CallSiteQuery(
                "com.ex.TwoLineCaller", "run", 3, "foo", 1, new CallSiteQuery.Range(4, 5)));

        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().descriptor()).isEqualTo("(Ljava/lang/String;)V");
        // Proof the range's BEGIN line is not where the invoke lives — this is what kills an equality rule.
        assertThat(enricher.callSiteLines(new CallerQuery("com.ex.TwoLineCaller", "run", 3), "foo", 1))
                .containsExactly(5, 6)
                .doesNotContain(4);
    }

    // ---------------------------------------------------------------------------------------------
    // US1 AS-5 / FR-003 — the anti-regression. One target from three lines is still ONE target.
    // ---------------------------------------------------------------------------------------------

    @Test
    void oneTargetInvokedFromThreeLinesStillResolvesAndIsNeverAmbiguous(@TempDir Path dir) throws IOException {
        AsmBytecodeEnricher enricher = enricher(dir);

        // Three attributed lines for one (name, arity) — a per-line SPLIT of the distinct-target set would
        // make this look like three targets and start reporting AMBIGUOUS.
        assertThat(enricher.callSiteLines(new CallerQuery("com.ex.RepeatedCaller", "run", 1), "bar", 0))
                .containsExactly(4, 5, 6);

        // No range: the whole-bucket path must still see exactly one distinct target.
        Optional<CallTargetFacts> whole = enricher.resolveCallSite(
                new CallSiteQuery("com.ex.RepeatedCaller", "run", 1, "bar", 0));
        assertThat(whole).isPresent();
        assertThat(whole.orElseThrow().declaringTypeFqn()).isEqualTo("com.ex.Api");
        assertThat(whole.orElseThrow().descriptor()).isEqualTo("()V");

        // A range covering ALL THREE lines must also resolve — the union is one distinct target.
        Optional<CallTargetFacts> spanning = enricher.resolveCallSite(new CallSiteQuery(
                "com.ex.RepeatedCaller", "run", 1, "bar", 0, new CallSiteQuery.Range(4, 6)));
        assertThat(spanning).isPresent();
        assertThat(spanning.orElseThrow().descriptor()).isEqualTo("()V");

        assertThat(BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.CALL_AMBIGUOUS)).isEmpty();
    }

    // ---------------------------------------------------------------------------------------------
    // FR-005a — supplying a range can never resolve LESS than omitting one.
    // ---------------------------------------------------------------------------------------------

    @Test
    void uniqueWholeBucketStillResolvesWhenTheRangeContainsNoInvoke(@TempDir Path dir) throws IOException {
        AsmBytecodeEnricher enricher = enricher(dir);

        // `bar` has ONE distinct target; line 99 contains none of its invokes. The range must not turn a
        // resolvable call into an unresolvable one.
        Optional<CallTargetFacts> facts = enricher.resolveCallSite(new CallSiteQuery(
                "com.ex.RepeatedCaller", "run", 1, "bar", 0, new CallSiteQuery.Range(99, 99)));

        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().declaringTypeFqn()).isEqualTo("com.ex.Api");
        assertThat(facts.orElseThrow().descriptor()).isEqualTo("()V");
        assertThat(facts.orElseThrow().confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void malformedRangeBehavesAsNoPositionRatherThanThrowing(@TempDir Path dir) throws IOException {
        AsmBytecodeEnricher enricher = enricher(dir);

        // begin > end: invalid. Must not throw, must not match, must fall back.
        Optional<CallTargetFacts> resolvable = enricher.resolveCallSite(new CallSiteQuery(
                "com.ex.RepeatedCaller", "run", 1, "bar", 0, new CallSiteQuery.Range(9, 4)));
        assertThat(resolvable).isPresent();
        assertThat(resolvable.orElseThrow().descriptor()).isEqualTo("()V");

        Optional<CallTargetFacts> ambiguous = enricher.resolveCallSite(new CallSiteQuery(
                "com.ex.TwoLineCaller", "run", 3, "foo", 1, new CallSiteQuery.Range(0, -1)));
        assertThat(ambiguous).isEmpty();
        assertThat(onlyAmbiguityDetails()).containsEntry(JavaParseDiagnosticCodes.LINE_ANCHORING,
                JavaParseDiagnosticCodes.LINE_ANCHORING_NO_QUERY_POSITION);
    }

    // ---------------------------------------------------------------------------------------------
    // FR-010 — the four exhaustive tokens, one test each, each asserting the FULL outcome.
    // ---------------------------------------------------------------------------------------------

    @Test
    void tokenIsNoQueryPositionWhenTheQueryCarriesNoRange(@TempDir Path dir) throws IOException {
        Optional<CallTargetFacts> facts = enricher(dir)
                .resolveCallSite(new CallSiteQuery("com.ex.TwoLineCaller", "run", 3, "foo", 1));

        assertThat(facts).isEmpty();
        assertThat(onlyAmbiguityDetails()).containsEntry(JavaParseDiagnosticCodes.LINE_ANCHORING,
                JavaParseDiagnosticCodes.LINE_ANCHORING_NO_QUERY_POSITION);
    }

    @Test
    void tokenIsUnavailableWhenTheClassCarriesNoLineTable(@TempDir Path dir) throws IOException {
        // US1 AS-2: compiled -g:none, so the feature is inert by construction and today's outcome stands.
        AsmBytecodeEnricher enricher = enricherWithoutDebugInfo(dir);

        Optional<CallTargetFacts> facts = enricher.resolveCallSite(new CallSiteQuery(
                "com.ex.TwoLineCaller", "run", 3, "foo", 1, new CallSiteQuery.Range(5, 5)));

        assertThat(facts).isEmpty();
        assertThat(enricher.callSiteLines(new CallerQuery("com.ex.TwoLineCaller", "run", 3), "foo", 1))
                .isEmpty();
        assertThat(onlyAmbiguityDetails())
                .containsEntry("distinctTargets", 2)
                .containsEntry(JavaParseDiagnosticCodes.LINE_ANCHORING,
                        JavaParseDiagnosticCodes.LINE_ANCHORING_UNAVAILABLE);
    }

    @Test
    void tokenIsNoInvokeInRangeWhenLinesExistButNoneIsContained(@TempDir Path dir) throws IOException {
        Optional<CallTargetFacts> facts = enricher(dir).resolveCallSite(new CallSiteQuery(
                "com.ex.TwoLineCaller", "run", 3, "foo", 1, new CallSiteQuery.Range(40, 41)));

        assertThat(facts).isEmpty();
        assertThat(onlyAmbiguityDetails())
                .containsEntry("distinctTargets", 2)
                .containsEntry(JavaParseDiagnosticCodes.LINE_ANCHORING,
                        JavaParseDiagnosticCodes.LINE_ANCHORING_NO_INVOKE_IN_RANGE);
    }

    @Test
    void tokenIsNotUniqueWhenBothOverloadsShareTheRange(@TempDir Path dir) throws IOException {
        // US1 AS-3: both invokes on one source line — the line genuinely cannot decide.
        Optional<CallTargetFacts> facts = enricher(dir).resolveCallSite(new CallSiteQuery(
                "com.ex.SameLineCaller", "run", 3, "foo", 1, new CallSiteQuery.Range(5, 5)));

        assertThat(facts).isEmpty();
        assertThat(onlyAmbiguityDetails())
                .containsEntry("caller", "com.ex.SameLineCaller#run#3")
                .containsEntry("distinctTargets", 2)
                .containsEntry(JavaParseDiagnosticCodes.LINE_ANCHORING,
                        JavaParseDiagnosticCodes.LINE_ANCHORING_NOT_UNIQUE);
    }

    // ---------------------------------------------------------------------------------------------
    // FR-009 — the fence is STRUCTURAL: fenced-lane frames are absent from the line record entirely.
    // ---------------------------------------------------------------------------------------------

    @Test
    void lineRecordExcludesMethodReferenceAndLambdaBodyFramesButKeepsDirectInvokes(@TempDir Path dir)
            throws IOException {
        BytecodeFixtures.Source sink0 = new BytecodeFixtures.Source(
                "com.ex.Sink",
                """
                package com.ex;
                public class Sink {
                    public void accept(String s) {}
                    public void direct() {}
                }
                """);
        BytecodeFixtures.Source mixed = new BytecodeFixtures.Source(
                "com.ex.Mixed",
                """
                package com.ex;
                import java.util.List;
                public class Mixed {
                    void run(Sink s, List<String> items) {
                        s.direct();
                        items.forEach(s::accept);
                        items.forEach(item -> s.accept(item));
                    }
                }
                """);
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(sink0, mixed));
        sink = new ArrayList<>();
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, sink));
        CallerQuery caller = new CallerQuery("com.ex.Mixed", "run", 2);

        // POSITIVE CONTROL: without this, every absence assertion below would pass vacuously whenever
        // linesFor returned empty for an unrelated reason.
        assertThat(enricher.callSiteLines(caller, "direct", 0)).containsExactly(5);

        // `accept` is arity 1 in BOTH fenced constructs (`s::accept` and `s.accept(item)`), so this is
        // the signature that would surface a leak. Asserting arity 0 instead would be a decoy: no such
        // invoke exists, so it is empty whatever the implementation does.
        assertThat(enricher.callSiteLines(caller, "accept", 1))
                .as("neither the method reference (245) nor the lambda-body invoke (246) may appear "
                        + "in the enclosing member's line record")
                .isEmpty();

        // FR-009 is "must not CONTAIN", not merely "must not consult": the lambda$ synthetic frame must
        // have no line record of its own either, so no future caller can reach one by querying it
        // directly. (The frame really exists in the bytecode — 246 reads its invokes — so this is an
        // absence assertion about a key that is genuinely present in the class file.)
        //
        // The arity MUST be 2, not 1: javac desugars `item -> s.accept(item)` to
        // `lambda$run$0(Sink, String)` — the CAPTURED receiver plus the SAM parameter. Querying arity 1
        // would name a frame that does not exist, so it would be empty whatever the implementation does
        // — the same decoy shape this test previously had for `accept`.
        assertThat(enricher.callSiteLines(new CallerQuery("com.ex.Mixed", "lambda$run$0", 2), "accept", 1))
                .as("the lambda$ frame's own invokes must not be line-recorded either (FR-009)")
                .isEmpty();
    }
}
