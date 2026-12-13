package io.effective.retrieval.tests.eval;

import io.effective.retrieval.tests.eval.CallsiteAnswerKey.CallKind;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.Category;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.Expectation;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.GroundTruthCallsite;
import io.effective.retrieval.tests.eval.JavaCallsiteGroundTruthHarnessTest.CallsiteScorer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 089 — the GATE: scores the resolver with the symbol-solver lane ENABLED against the feature
 * 117 ground truth, and asserts (a) NO precision regression vs the 117 default-mode baseline and (b)
 * recall RISES to 1.0 in the four headroom categories (INHERITED_METHOD, GENERIC_BASE,
 * OVERLOAD_SAME_ARITY, STATIC_IMPORT) plus VAR_RECEIVER.
 *
 * <p>Oracle integrity (the most important guard): the feature-117 {@link CallsiteAnswerKey} and its
 * default-mode baseline are NOT modified. The enabled-mode honest ideal differs for exactly two
 * categories — VAR_RECEIVER (the solver legitimately types the {@code var} initializer to
 * {@code Battery#charge()}; a real recall gain) — so this test uses an ENABLED-MODE OVERRIDE answer
 * key for that single category. AMBIGUOUS_TYPE stays NO_LINK via the conservative simple-name
 * ambiguity guard, matching the 117 expectation, so it is NOT overridden. Every change is a documented
 * honest ideal, never a relaxation to mask a wrong resolution.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JavaCallsiteSymbolSolverHarnessTest {

    private CallsiteScorer scorer;

    @BeforeAll
    void index() throws IOException {
        Path root = Files.createTempDirectory("089-callsite-symbolsolver-");
        CallsiteFixtureLoader.Loaded loaded = CallsiteFixtureLoader.loadInto(root, true);
        this.scorer = new CallsiteScorer(loaded.snapshot(), loaded.manifest().diagnostics());
    }

    // ---- enabled-mode committed baseline ---------------------------------------------------------

    /**
     * ENABLED-MODE per-category baseline (symbol-solver lane ON, scored against the enabled-mode answer
     * key below). Compared to the 117 default-mode baseline:
     * <ul>
     *   <li>INHERITED_METHOD, GENERIC_BASE, OVERLOAD_SAME_ARITY, STATIC_IMPORT: 0.0/0.0 → 1.0/1.0
     *       (the headroom recall gain — the whole point of 089).</li>
     *   <li>VAR_RECEIVER: 1.0/1.0 — STILL perfect, but now via an EMITS_LINK ideal (the solver types
     *       the {@code var}); the 117 default key scored it 1.0/1.0 as a correct ABSENCE.</li>
     *   <li>Every other category unchanged at 1.0/1.0 (precision ≥ baseline; NO regression).</li>
     * </ul>
     */
    static final Map<Category, double[]> ENABLED_PER_CATEGORY_BASELINE = enabledBaseline();

    private static Map<Category, double[]> enabledBaseline() {
        Map<Category, double[]> m = new LinkedHashMap<>();
        m.put(Category.FIELD_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.PARAMETER_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.LOCAL_VAR_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.VAR_RECEIVER, new double[] {1.0, 1.0});            // 089: solver types the var
        m.put(Category.NEW_CONSTRUCTOR, new double[] {1.0, 1.0});
        m.put(Category.INHERITED_METHOD, new double[] {1.0, 1.0});        // 089: +recall (was 0.0/0.0)
        // CG2 (Feature 274): redirect retired — edge now targets the interface method via the
        // symbol-solver lane (still 1.0/1.0)
        m.put(Category.SINGLE_IMPL_INTERFACE, new double[] {1.0, 1.0});   // symbol-solver to interface
        m.put(Category.MULTI_IMPL_INTERFACE, new double[] {1.0, 1.0});    // interface method kept
        m.put(Category.OVERLOAD_DIFF_ARITY, new double[] {1.0, 1.0});
        m.put(Category.OVERLOAD_SAME_ARITY, new double[] {1.0, 1.0});     // 089: +recall (was 0.0/0.0)
        m.put(Category.GENERIC_BASE, new double[] {1.0, 1.0});            // 089: +recall (was 0.0/0.0)
        m.put(Category.STATIC_IMPORT, new double[] {1.0, 1.0});           // 089: +recall (was 0.0/0.0)
        m.put(Category.EXTERNAL_RECEIVER, new double[] {1.0, 1.0});       // correctly no link
        m.put(Category.AMBIGUOUS_TYPE, new double[] {1.0, 1.0});          // ambiguity guard ⇒ no link
        m.putAll(feature304EnabledBaseline());
        return m;
    }

    /**
     * Feature 304 (ROADMAP #65), T027 — MEASURED enabled-mode scores for the six categories feature
     * 304 added. This is the extended symbol-solver baseline ROADMAP #69 needs; #69 must be told it
     * already exists rather than re-deriving it.
     *
     * <p><b>The finding, and it is the largest one in feature 304.</b> Every category that scores
     * 0.000 recall under the DEFAULT posture scores <b>1.000</b> here. The five shapes the extension
     * was built to expose — generic type-argument receivers, ternary receivers, array-element
     * receivers, lambda-parameter receivers, and same-arity overloads separated only by a
     * project-local argument type — are all resolved by the {@code javaparser-symbol-solver} enricher
     * that already ships, opt-in and default-off.
     *
     * <p>So the default posture's capability gap is not a missing capability. It is a switch. That
     * reframes what #65 was asking: the cheap move is understanding what turning the existing lane on
     * costs (#69), not building a new binder (#74).
     *
     * <p>This does NOT breach FR-016. Feature 304 flips no posture: the 089 harness has run this lane
     * since feature 089, and Axis A is still scored from the default-posture harness (T028). What
     * changed here is only that this class's baseline now covers every category in the answer key —
     * previously it iterated its own 14-entry map and silently left the six new ones unscored.
     */
    private static Map<Category, double[]> feature304EnabledBaseline() {
        Map<Category, double[]> m = new LinkedHashMap<>();
        // Unchanged from default mode: the chain already walked end to end without the solver.
        // Precision stays 1/3 for the structural reason recorded in the 117 baseline, not a defect.
        m.put(Category.FLUENT_CHAIN, new double[] {0.333, 1.0});
        // All five: 0.0/0.0 in default mode -> 1.0/1.0 here.
        m.put(Category.GENERIC_TYPE_ARGUMENT_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.TERNARY_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.ARRAY_ACCESS_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.LAMBDA_PARAMETER_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.OVERLOAD_SAME_ARITY_DISCRIMINATING, new double[] {1.0, 1.0});
        return m;
    }

    /**
     * The ENABLED-MODE answer key = the committed 117 key, with VAR_RECEIVER's honest ideal updated to
     * the link the solver now resolves. Everything else (incl. AMBIGUOUS_TYPE NO_LINK) is verbatim.
     */
    static List<GroundTruthCallsite> enabledModeAnswerKey() {
        List<GroundTruthCallsite> out = new ArrayList<>();
        for (GroundTruthCallsite site : CallsiteAnswerKey.entries()) {
            if (site.category() == Category.VAR_RECEIVER) {
                out.add(new GroundTruthCallsite("var-receiver", Category.VAR_RECEIVER,
                        "EngineUser#viaVar()", CallKind.METHOD, Expectation.EMITS_LINK,
                        "com.example.gt.Battery#charge()"));
            } else {
                out.add(site);
            }
        }
        return List.copyOf(out);
    }

    private CallsiteScorer.CategoryScore scoreEnabled(Category category) {
        List<GroundTruthCallsite> sites = enabledModeAnswerKey().stream()
                .filter(s -> s.category() == category).toList();
        return scorer.score(sites);
    }

    // ---- SC-001 / FR-008 / FR-009: gate ----------------------------------------------------------

    /**
     * Feature 304 (T027): print every category the ANSWER KEY carries, not just the ones this class
     * baselines. The gate below iterates its own baseline map, so a category added to the key but not
     * to the map is silently unscored — which is exactly what happened when feature 304 added six.
     */
    @org.junit.jupiter.api.AfterAll
    void printEnabledScorecard() {
        StringBuilder sb = new StringBuilder("\n=== 089 Symbol-Solver Enabled-Mode Scorecard ===\n");
        List<Category> inKey = enabledModeAnswerKey().stream()
                .map(GroundTruthCallsite::category).distinct().toList();
        for (Category category : inKey) {
            CallsiteScorer.CategoryScore score = scoreEnabled(category);
            sb.append(String.format("  %-34s prec=%.3f recall=%.3f%n",
                    category, score.precision(), score.recall()));
        }
        System.out.println(sb);
    }

    @Test
    void enabledModePerCategoryMatchesCommittedEnabledBaseline() {
        for (Category category : ENABLED_PER_CATEGORY_BASELINE.keySet()) {
            CallsiteScorer.CategoryScore score = scoreEnabled(category);
            double[] expected = ENABLED_PER_CATEGORY_BASELINE.get(category);
            assertThat(score.precision()).as("enabled precision[" + category + "]").isEqualTo(expected[0]);
            assertThat(score.recall()).as("enabled recall[" + category + "]").isEqualTo(expected[1]);
        }
    }

    @Test
    void theEnabledBaselineCoversEveryCategoryInTheAnswerKey() {
        // Feature 304 (T027). The gate above iterates THIS CLASS'S baseline map, not the answer key,
        // so a category added to the key but not to the map is scored by nothing and the suite stays
        // green — which is precisely what happened when feature 304 added six categories. Whoever
        // extends the key next gets a failure here instead of silent under-coverage.
        List<Category> inKey = enabledModeAnswerKey().stream()
                .map(GroundTruthCallsite::category).distinct().toList();
        assertThat(ENABLED_PER_CATEGORY_BASELINE.keySet())
                .as("every answer-key category must carry an enabled-mode baseline")
                .containsExactlyInAnyOrderElementsOf(inKey);
    }

    @Test
    void everyDefaultModeRecallGapIsClosedByTheSymbolSolverLane() {
        // Feature 304's headline result, asserted rather than left to a printed scorecard. Every
        // category the DEFAULT posture scores at 0.0 recall must reach 1.0 here. If a future change
        // breaks one of these, the claim "the gap is a switch, not a capability" stops being true and
        // ROADMAP #69's premise needs revisiting — this test is where that surfaces.
        Map<Category, double[]> defaultBaseline =
                JavaCallsiteGroundTruthHarnessTest.COMMITTED_PER_CATEGORY_BASELINE;
        List<Category> zeroInDefaultMode = defaultBaseline.entrySet().stream()
                .filter(e -> e.getValue()[1] == 0.0).map(Map.Entry::getKey).toList();

        assertThat(zeroInDefaultMode).as("sanity: there ARE default-mode recall gaps to close")
                .isNotEmpty();
        for (Category gap : zeroInDefaultMode) {
            assertThat(scoreEnabled(gap).recall())
                    .as("default-mode recall gap " + gap + " closed by the symbol-solver lane")
                    .isEqualTo(1.0);
        }
    }

    @Test
    void headroomCategoriesRecallRoseToOne() {
        for (Category headroom : List.of(Category.INHERITED_METHOD, Category.GENERIC_BASE,
                Category.OVERLOAD_SAME_ARITY, Category.STATIC_IMPORT)) {
            CallsiteScorer.CategoryScore score = scoreEnabled(headroom);
            assertThat(score.recall()).as("headroom recall[" + headroom + "] rose from 0.0").isEqualTo(1.0);
            assertThat(score.precision()).as("headroom precision[" + headroom + "]").isEqualTo(1.0);
        }
    }

    @Test
    void noPrecisionRegressionVsDefaultBaseline() {
        // Every category at 1.0 precision in the 117 default-mode baseline MUST stay >= 1.0 here.
        Map<Category, double[]> defaultBaseline = JavaCallsiteGroundTruthHarnessTest.COMMITTED_PER_CATEGORY_BASELINE;
        for (Map.Entry<Category, double[]> entry : defaultBaseline.entrySet()) {
            double defaultPrecision = entry.getValue()[0];
            if (defaultPrecision == 1.0) {
                CallsiteScorer.CategoryScore enabled = scoreEnabled(entry.getKey());
                assertThat(enabled.precision())
                        .as("no precision regression for 1.0 category " + entry.getKey())
                        .isGreaterThanOrEqualTo(1.0);
            }
        }
    }

    @Test
    void singleImplInterfaceAttachesToInterfaceMethodInEnabledMode() {
        // CG2 (Feature 274): the 064 single-implementor redirect is RETIRED. SINGLE_IMPL_INTERFACE now
        // resolves to the STATIC interface method via the ordinary symbol-solver strategy (polymorphic
        // reach is a query-time concern), NOT to the concrete implementor.
        boolean attachedToInterface = scorer.callsLinksForTest().stream()
                .anyMatch(l -> l.sourceId().endsWith("InterfaceUser#singleImplCall()")
                        && l.targetId().endsWith("com.example.gt.Greeter#greet()")
                        && "symbol-solver".equals(String.valueOf(l.fields().get("resolutionStrategy"))));
        assertThat(attachedToInterface)
                .as("CG2: single-impl-interface attaches to Greeter#greet via symbol-solver")
                .isTrue();
        // And the retired strategy marker is no longer emitted anywhere.
        boolean noRedirectMarker = scorer.callsLinksForTest().stream()
                .noneMatch(l -> "single-implementor-interface".equals(
                        String.valueOf(l.fields().get("resolutionStrategy"))));
        assertThat(noRedirectMarker)
                .as("CG2: single-implementor-interface strategy marker retired")
                .isTrue();
    }

    @Test
    void strategyMixUsesSymbolSolverAndNoDeclaringClassFallback() {
        Map<String, Integer> mix = scorer.strategyMix();
        assertThat(mix).as("symbol-solver strategy present").containsKey("symbol-solver");
        // CG2 (Feature 274): redirect retired — the single-implementor-interface strategy is gone; the
        // single-impl site is now one of the ordinary symbol-solver edges.
        assertThat(mix).as("064 redirect strategy retired").doesNotContainKey("single-implementor-interface");
        assertThat(mix).as("no declaring-class fallback in enabled mode").doesNotContainKey("declaring-class-fallback");
    }

    // ---- SC-005: determinism ---------------------------------------------------------------------

    @Test
    void enabledModeIsDeterministicAcrossReRuns() throws IOException {
        Path freshRoot = Files.createTempDirectory("089-callsite-symbolsolver-rerun-");
        CallsiteFixtureLoader.Loaded reindexed = CallsiteFixtureLoader.loadInto(freshRoot, true);
        CallsiteScorer rescored = new CallsiteScorer(reindexed.snapshot(), reindexed.manifest().diagnostics());
        assertThat(rescored.signature()).isEqualTo(scorer.signature());
    }
}
