package io.effective.retrieval.tests.eval;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.CallKind;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.Category;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.Expectation;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.GroundTruthCallsite;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestWatcher;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 117 (082+J) — labeled Java callsite ground-truth harness. Indexes the generic synthetic
 * callsite fixture (not derived from a real corpus) via {@link CallsiteFixtureLoader}, reads the emitted
 * project-local {@code calls}/constructor links (with their {@code confidence} +
 * {@code resolutionStrategy} from feature 084) and the feature-084 honesty diagnostics from the
 * {@link io.effective.retrieval.core.runtime.index.IndexingManifest}, scores them against the
 * hand-labeled {@link CallsiteAnswerKey} ground truth, and asserts a committed golden baseline:
 * per-category precision/recall, the resolution-strategy mix, the confidence-band mix, and the
 * feature-084 diagnostic counts.
 *
 * <p>This GATES feature 089 (the {@code javaparser-symbol-solver} adoption): 089 must, after swapping
 * in symbol-solver, keep every category's precision at or above this baseline (no precision
 * regression) and may raise recall in INHERITED_METHOD / OVERLOAD_SAME_ARITY / GENERIC_BASE /
 * STATIC_IMPORT (the recorded headroom). The baseline constants below are the reference. They are a
 * reviewable diff, NOT auto-derived at runtime (a self-referential baseline cannot detect a
 * regression — the score is computed against the GROUND TRUTH, not against the emitted links).
 *
 * <p>{@link JavaCallsiteSensitivityTest} proves the metric is falsifiable.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(JavaCallsiteGroundTruthHarnessTest.GreenRunWatcher.class)
class JavaCallsiteGroundTruthHarnessTest {

    private CallsiteScorer scorer;

    /**
     * Feature 304 (T005a) — records whether this class ran fully green, for
     * {@link AnswerKeyScoreExport}'s {@code green} field.
     *
     * <p>{@code @AfterAll} fires whether or not the assertions passed, so the export exists on a red
     * run too. Axis A must be able to tell the difference, and the file's mere existence cannot say
     * it. A <b>disabled</b> test counts as not-green for the same reason a skipped assertion is not a
     * passed one: the export is only trustworthy from a run where every check actually executed.
     */
    static final class GreenRunWatcher implements TestWatcher {
        static volatile boolean allGreen = true;

        @Override public void testFailed(ExtensionContext context, Throwable cause) {
            allGreen = false;
        }

        @Override public void testAborted(ExtensionContext context, Throwable cause) {
            allGreen = false;
        }

        @Override public void testDisabled(ExtensionContext context, Optional<String> reason) {
            allGreen = false;
        }
    }

    @BeforeAll
    void index() throws IOException {
        Path root = Files.createTempDirectory("117-callsite-groundtruth-");
        CallsiteFixtureLoader.Loaded loaded = CallsiteFixtureLoader.loadInto(root);
        this.scorer = new CallsiteScorer(loaded.snapshot(), loaded.manifest().diagnostics());
    }

    // ---- US1: per-category precision/recall vs committed baseline (SC-001) --------------------

    @Test
    void perCategoryPrecisionRecallMatchesCommittedBaseline() {
        Map<Category, double[]> baseline = COMMITTED_PER_CATEGORY_BASELINE;
        // Every required category is present in the answer key and in the baseline.
        assertThat(scorer.categories()).containsExactlyInAnyOrderElementsOf(baseline.keySet());
        for (Category category : baseline.keySet()) {
            CallsiteScorer.CategoryScore score = scorer.score(category);
            double[] expected = baseline.get(category);
            assertThat(score.precision())
                    .as("precision[" + category + "]")
                    .isEqualTo(expected[0]);
            assertThat(score.recall())
                    .as("recall[" + category + "]")
                    .isEqualTo(expected[1]);
        }
    }

    // ---- Feature 304: FR-013 / SC-004 — the 14 pre-existing categories are frozen EXACTLY --------

    @Test
    void theFourteenPreExistingCategoriesAreExactlyUnchangedByTheAnswerKeyExtension() {
        // A hard gate, not an expectation (FR-013). Six new categories were added by introducing new
        // fixture CLASSES only — no edit to any pre-existing fixture file — so nothing can move a
        // pre-existing site's resolution. This test is what makes that a checked property rather than
        // a claim about how carefully the change was made.
        //
        // If this fails, the extension perturbed the thing it was required to leave alone, and the
        // whole comparison against the pre-304 answer key is void — Axis A would be measuring a
        // different resolver than the one the baseline describes.
        for (Map.Entry<Category, double[]> frozen : PRE_304_PER_CATEGORY_BASELINE.entrySet()) {
            CallsiteScorer.CategoryScore score = scorer.score(frozen.getKey());
            assertThat(score.precision())
                    .as("FROZEN precision[" + frozen.getKey() + "]").isEqualTo(frozen.getValue()[0]);
            assertThat(score.recall())
                    .as("FROZEN recall[" + frozen.getKey() + "]").isEqualTo(frozen.getValue()[1]);
        }
    }

    @Test
    void noPreExistingCategoryGainedOrLostASite() {
        // FR-013's other half. Equal precision/recall would survive adding a site that happens to
        // score the same as the existing one, which would silently change what the category measures.
        Map<Category, Long> sitesPerCategory = CallsiteAnswerKey.entries().stream()
                .collect(java.util.stream.Collectors.groupingBy(GroundTruthCallsite::category,
                        java.util.stream.Collectors.counting()));
        for (Category frozen : PRE_304_PER_CATEGORY_BASELINE.keySet()) {
            assertThat(sitesPerCategory.get(frozen))
                    .as("site count for pre-existing category " + frozen).isEqualTo(1L);
        }
    }

    // ---- US1: resolution-strategy mix + confidence mix (SC-002) -------------------------------

    /**
     * Feature 304, T025 / FR-014 / SC-005 — ZERO UNATTRIBUTED MOVEMENT.
     *
     * <p>FR-014 permits the aggregate strategy and confidence mixes to move, but only with the delta
     * attributed site-by-site to the newly added call sites. Rather than write that attribution as a
     * table in a comment — which no build checks — this partitions the links by source and asserts the
     * PRE-EXISTING partition is bit-for-bit what it was before feature 304. Every unit of movement is
     * then attributable to a 304 source by construction, and any movement that is not shows up here as
     * a failure instead of being absorbed into a re-baselined total.
     */
    @Test
    void everyMixDeltaIsAttributableToTheNewlyAddedCallSites() {
        assertThat(scorer.strategyMix(link -> !isFeature304Source(link)))
                .as("strategy mix over PRE-304 sources only — must equal the pre-304 committed mix")
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "exact-member", 9,
                        "declaring-class-fallback", 11,
                        "method-chain-receiver", 1));
        assertThat(scorer.confidenceMix(link -> !isFeature304Source(link)))
                .as("confidence mix over PRE-304 sources only — must equal the pre-304 committed mix")
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        Confidence.INFERRED, 9,
                        Confidence.HEURISTIC, 12));
    }

    /**
     * Fixture classes introduced by feature 304. Matched on the link's SOURCE only — a pre-existing
     * source calling into a new class would still belong to the pre-304 partition, and must, or the
     * partition would hide exactly the perturbation FR-013 forbids.
     *
     * <p>Word-boundary matched so {@code Battery} (pre-existing) is not confused with
     * {@code BatteryAction} (new), and {@code Router} is not matched inside a longer identifier.
     */
    private static final List<String> FEATURE_304_FIXTURE_CLASSES = List.of(
            "ChainStart", "ChainMiddle", "ChainTail", "FluentChainUser",
            "Holder", "RedLabel", "BlueLabel", "GenericArgumentUser",
            "TernaryUser", "ArrayAccessUser", "BatteryAction", "LambdaParameterUser",
            "Router", "DiscriminatingOverloadUser");

    private static boolean isFeature304Source(Link link) {
        String sourceId = link.sourceId();
        return FEATURE_304_FIXTURE_CLASSES.stream()
                .anyMatch(name -> sourceId.matches(".*\\b" + name + "\\b.*"));
    }

    @Test
    void resolutionStrategyMixMatchesCommittedBaseline() {
        assertThat(scorer.strategyMix())
                .as("resolution-strategy mix over all fixture calls links")
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        // CG2 (Feature 274): redirect retired — the single-impl-interface site now
                        // resolves via exact-member (7 -> 8) and the single-implementor-interface
                        // strategy is gone (target moved to interface method).
                        // CG5 (Feature 277): the VAR_RECEIVER site (`var inferred = new Battery();
                        // inferred.charge()`) now types the var from its `new Battery()` initializer (D4),
                        // resolving via exact-member to Battery#charge() (8 -> 9). +1 recovered edge.
                        //
                        // Feature 304 (+3, 9 -> 12): ChainStart#begin() resolves exact-member on the
                        // typed field `start`; the two remaining are constructor edges from the new
                        // fixture classes' field initializers.
                        "exact-member", 12,
                        // Feature 304 (+8, 11 -> 19): constructor edges from the new fixture classes'
                        // field initializers, plus router.route(engine) falling back to the declaring
                        // class because the same-arity overloads cannot be told apart by type.
                        "declaring-class-fallback", 19,
                        // Feature 210: DiagnosticUser.make().describe() is now resolved as a TRUE
                        // method-chain-receiver HEURISTIC edge to BaseEntity#describe() (was unresolved).
                        //
                        // Feature 304 (+2, 1 -> 3): FLUENT_CHAIN's second and third hops —
                        // .next() on the result of begin(), and .finish() on the result of next().
                        // This is the positive result of the extension: the chain walks end to end.
                        "method-chain-receiver", 3));
    }

    @Test
    void confidenceMixMatchesCommittedBaseline() {
        assertThat(scorer.confidenceMix())
                .as("confidence-band mix over all fixture calls links")
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        // CG5 (Feature 277): +1 INFERRED for the recovered VAR_RECEIVER edge
                        // (`var inferred = new Battery(); inferred.charge()` -> Battery#charge(), exact-member).
                        //
                        // Feature 304 (+3, 9 -> 12): the three new exact-member edges above.
                        Confidence.INFERRED, 12,
                        // Feature 210: +1 HEURISTIC for the new method-chain-receiver edge
                        // (DiagnosticUser.make().describe() -> BaseEntity#describe()).
                        //
                        // Feature 304 (+10, 12 -> 22): the eight new declaring-class-fallback edges
                        // and the two new method-chain-receiver hops.
                        Confidence.HEURISTIC, 22));
    }

    // ---- US1: feature-084 honesty diagnostic counts (FR-005) ----------------------------------

    @Test
    void feature084DiagnosticCountsMatchCommittedBaseline() {
        assertThat(scorer.diagnosticCounts())
                .as("feature-084 honesty diagnostic counts emitted while indexing the fixture")
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "java.call_resolution_fallback", 10,
                        "java.ambiguous_call_reference", 1,
                        // Feature 210: DiagnosticUser.make().describe() now resolves (true edge), so its
                        // receiver-unresolved diagnostic is gone — 2 -> 1.
                        //
                        // Feature 304 (+4, 1 -> 5): exactly the four new categories whose receiver the
                        // resolver cannot type — GENERIC_TYPE_ARGUMENT_RECEIVER, TERNARY_RECEIVER,
                        // ARRAY_ACCESS_RECEIVER, LAMBDA_PARAMETER_RECEIVER. Each gives up HONESTLY
                        // (a diagnostic, no edge) rather than emitting a wrong one, which is why their
                        // precision is 0.0 from an empty attribution rather than from a bad target.
                        //
                        // Feature 471 (-1, 5 -> 4): Calculator's `Integer.toString(value)` names
                        // java.lang.Integer, which Java imports implicitly, so it is now external.
                        "java.call_receiver_unresolved", 4,
                        // Feature 304 kept this at 2: the fixture deliberately uses a PROJECT-LOCAL
                        // functional interface (BatteryAction) rather than java.util.function.
                        // Feature 471 (+1, 2 -> 3): the Integer.toString call above moved here.
                        "java.external_dependency_target", 3));
    }

    // ---- determinism guard (SC-005) -----------------------------------------------------------

    @Test
    void scoringIsDeterministicAcrossReRuns() throws IOException {
        // Re-index a FRESH copy of the fixture and re-score: the full index->score signature must be
        // byte-identical (SC-005) — proves neither indexing nor scoring introduces ordering noise.
        Path freshRoot = Files.createTempDirectory("117-callsite-rerun-");
        CallsiteFixtureLoader.Loaded reindexed = CallsiteFixtureLoader.loadInto(freshRoot);
        CallsiteScorer rescored = new CallsiteScorer(reindexed.snapshot(), reindexed.manifest().diagnostics());
        assertThat(rescored.signature()).isEqualTo(scorer.signature());
    }

    /**
     * Feature 304 (T005a): print the scorecard, and export it as JSON for {@code binding_gap_rule.py}
     * Axis A. Exported unconditionally — a refused export and a missing one are different failures,
     * and only the file itself can report which (see {@link AnswerKeyScoreExport}).
     */
    @org.junit.jupiter.api.AfterAll
    void printAndExportScorecard() throws IOException {
        System.out.println(scorer.render());
        Map<Category, double[]> measured = new LinkedHashMap<>();
        for (Category category : scorer.categories()) {
            CallsiteScorer.CategoryScore score = scorer.score(category);
            measured.put(category, new double[] {score.precision(), score.recall()});
        }
        Path out = AnswerKeyScoreExport.write(AnswerKeyScoreExport.document(
                new AnswerKeyScoreExport.Inputs(CallsiteAnswerKey.entries(), scorer::idealTargetHit,
                        measured, COMMITTED_PER_CATEGORY_BASELINE, GreenRunWatcher.allGreen)));
        System.out.println("[304 T005a] answer-key scores -> " + out.toAbsolutePath());
    }

    /**
     * COMMITTED GOLDEN BASELINE (measured against the current hand-rolled resolver, 2026-06-02).
     * Format: {precision, recall}. Categories the resolver gets right score 1.0/1.0; categories where
     * the current resolver is coarser than ideal symbol resolution (no superclass member walk, no
     * param-type overload disambiguation, no static-import target resolution) score precision 0.0 —
     * that gap is the headroom feature 089 may close WITHOUT lowering any 1.0 category.
     */
    static final Map<Category, double[]> COMMITTED_PER_CATEGORY_BASELINE = committedBaseline();

    private static Map<Category, double[]> committedBaseline() {
        Map<Category, double[]> m = new LinkedHashMap<>();
        m.put(Category.FIELD_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.PARAMETER_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.LOCAL_VAR_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.VAR_RECEIVER, new double[] {1.0, 1.0});            // CG5 (277): now correctly emits the recovered link
        m.put(Category.NEW_CONSTRUCTOR, new double[] {1.0, 1.0});
        m.put(Category.INHERITED_METHOD, new double[] {0.0, 0.0});        // headroom: fallback to subclass
        // CG2 (Feature 274): redirect retired — edge now targets the interface method (still 1.0/1.0)
        m.put(Category.SINGLE_IMPL_INTERFACE, new double[] {1.0, 1.0});   // exact-member to interface
        m.put(Category.MULTI_IMPL_INTERFACE, new double[] {1.0, 1.0});    // interface method
        m.put(Category.OVERLOAD_DIFF_ARITY, new double[] {1.0, 1.0});
        m.put(Category.OVERLOAD_SAME_ARITY, new double[] {0.0, 0.0});     // headroom: type-blind fallback
        m.put(Category.GENERIC_BASE, new double[] {0.0, 0.0});            // headroom: fallback, no base walk
        m.put(Category.STATIC_IMPORT, new double[] {0.0, 0.0});           // headroom: enclosing fallback
        m.put(Category.EXTERNAL_RECEIVER, new double[] {1.0, 1.0});       // correctly no link
        m.put(Category.AMBIGUOUS_TYPE, new double[] {1.0, 1.0});          // correctly no link + diagnostic
        m.putAll(feature304Baseline());
        return m;
    }

    /**
     * Feature 304 (ROADMAP #65), T023 — MEASURED baselines for the six new categories. These are what
     * the current stack actually achieves against the hand-labeled truth; five of the six are zero.
     *
     * <p><b>A poor score here is the deliverable, not a defect to tune away.</b> The categories were
     * chosen (research.md D1) because they are the shapes a binder exists to resolve, and recording
     * that the current resolver does not reach them is the measurement this feature was commissioned
     * to take. Do not "fix" a zero by weakening its ground-truth label — the label is the ideal static
     * target read from the fixture source (FR-012), and a label bent toward what the resolver happens
     * to emit makes the key self-referential and unable to record any gap at all.
     */
    private static Map<Category, double[]> feature304Baseline() {
        Map<Category, double[]> m = new LinkedHashMap<>();
        // RESOLVED. The three-hop chain walks end to end (method-chain-receiver 1 -> 3), so recall is
        // 1.0. Precision is 1/3 by construction, not by failure: the source method necessarily holds
        // three method calls and only the terminal one is the labeled target.
        m.put(Category.FLUENT_CHAIN, new double[] {0.333, 1.0});
        // NOT RESOLVED — the receiver's type lives in the container's type argument, which the
        // resolver does not read. Emits `java.call_receiver_unresolved` rather than a wrong edge.
        m.put(Category.GENERIC_TYPE_ARGUMENT_RECEIVER, new double[] {0.0, 0.0});
        // NOT RESOLVED — a conditional expression is not typed, though both branches are Battery.
        m.put(Category.TERNARY_RECEIVER, new double[] {0.0, 0.0});
        // NOT RESOLVED — no array-dimension stripping on the declared field type Battery[].
        m.put(Category.ARRAY_ACCESS_RECEIVER, new double[] {0.0, 0.0});
        // NOT RESOLVED — the lambda parameter's type comes only from BatteryAction#apply(Battery),
        // which requires resolving the target functional interface of the lambda.
        m.put(Category.LAMBDA_PARAMETER_RECEIVER, new double[] {0.0, 0.0});
        // NOT RESOLVED — same name, same arity, both project-local: type-blind selection cannot pick.
        m.put(Category.OVERLOAD_SAME_ARITY_DISCRIMINATING, new double[] {0.0, 0.0});
        return m;
    }

    /**
     * Feature 304, T024 / FR-013 / SC-004 — the 14 pre-existing categories' scores as they stood
     * BEFORE this feature, held independently of {@link #COMMITTED_PER_CATEGORY_BASELINE}.
     *
     * <p>Duplicated deliberately. If the freeze were expressed as "the baseline map is unchanged", a
     * single edit to that map would move the frozen values and the gate along with them, in one diff
     * that looks like a routine re-baseline. Extending the answer key must not perturb what the
     * pre-existing categories score; this constant is the only place that claim is anchored.
     */
    static final Map<Category, double[]> PRE_304_PER_CATEGORY_BASELINE = pre304Baseline();

    private static Map<Category, double[]> pre304Baseline() {
        Map<Category, double[]> m = new LinkedHashMap<>();
        m.put(Category.FIELD_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.PARAMETER_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.LOCAL_VAR_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.VAR_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.NEW_CONSTRUCTOR, new double[] {1.0, 1.0});
        m.put(Category.INHERITED_METHOD, new double[] {0.0, 0.0});
        m.put(Category.SINGLE_IMPL_INTERFACE, new double[] {1.0, 1.0});
        m.put(Category.MULTI_IMPL_INTERFACE, new double[] {1.0, 1.0});
        m.put(Category.OVERLOAD_DIFF_ARITY, new double[] {1.0, 1.0});
        m.put(Category.OVERLOAD_SAME_ARITY, new double[] {0.0, 0.0});
        m.put(Category.GENERIC_BASE, new double[] {0.0, 0.0});
        m.put(Category.STATIC_IMPORT, new double[] {0.0, 0.0});
        m.put(Category.EXTERNAL_RECEIVER, new double[] {1.0, 1.0});
        m.put(Category.AMBIGUOUS_TYPE, new double[] {1.0, 1.0});
        return m;
    }

    /**
     * Pure scorer over the indexed snapshot + diagnostics. Stateless w.r.t. the test; constructed
     * once and reused. Precision/recall are computed by comparing emitted links to the GROUND-TRUTH
     * answer key, never to the emitted links themselves.
     */
    static final class CallsiteScorer {
        private final List<Link> callsLinks;
        private final List<Diagnostic> diagnostics;

        CallsiteScorer(GraphSnapshot snapshot, List<Diagnostic> diagnostics) {
            List<Link> links = new ArrayList<>();
            for (Link link : snapshot.linksUnboundedScan()) {
                if ("calls".equals(link.type())) {
                    links.add(link);
                }
            }
            links.sort((a, b) -> a.id().compareTo(b.id()));
            this.callsLinks = List.copyOf(links);
            this.diagnostics = List.copyOf(diagnostics);
        }

        List<Category> categories() {
            return CallsiteAnswerKey.entries().stream().map(GroundTruthCallsite::category).distinct().toList();
        }

        /** Feature 089: expose the captured {@code calls} links for the enabled-mode harness assertions. */
        List<Link> callsLinksForTest() {
            return callsLinks;
        }

        record CategoryScore(double precision, double recall) {
        }

        CategoryScore score(Category category) {
            List<GroundTruthCallsite> sites = CallsiteAnswerKey.entries().stream()
                    .filter(s -> s.category() == category).toList();
            return score(sites);
        }

        /**
         * Score an arbitrary list of ground-truth sites (used by the sensitivity test).
         *
         * <p>Definitions (per-site decision, then aggregated):
         * <ul>
         *   <li><b>EMITS_LINK site</b>: a real edge is expected. It contributes 1 to the recall
         *       denominator (a relevant edge) and 1 to the recall numerator iff some attributed link
         *       hits the ground-truth target suffix. For precision it contributes its attributed
         *       links to the denominator and the truth-hitting ones to the numerator (so a wrong
         *       target lowers precision; a missing link lowers recall).</li>
         *   <li><b>NO_LINK site</b>: a correct ABSENCE is expected. It is one decision: precision and
         *       recall numerator/denominator each get +1, and the numerators get +1 iff NO link
         *       leaked (a spurious link lowers both).</li>
         * </ul>
         */
        CategoryScore score(List<GroundTruthCallsite> sites) {
            int precisionHits = 0;
            int precisionTotal = 0;
            int recallHits = 0;
            int recallTotal = 0;
            for (GroundTruthCallsite site : sites) {
                List<Link> attributed = attributedLinks(site);
                if (site.expectation() == Expectation.EMITS_LINK) {
                    boolean hit = idealTargetHit(site);
                    // precision: over emitted links for this site
                    precisionTotal += attributed.size();
                    precisionHits += hit ? 1 : 0;
                    // recall: this relevant edge is found iff hit
                    recallTotal += 1;
                    recallHits += hit ? 1 : 0;
                } else {
                    boolean correctAbsence = attributed.isEmpty();
                    precisionTotal += 1;
                    precisionHits += correctAbsence ? 1 : 0;
                    recallTotal += 1;
                    recallHits += correctAbsence ? 1 : 0;
                }
            }
            double precision = precisionTotal == 0 ? 0.0 : (double) precisionHits / precisionTotal;
            double recall = recallTotal == 0 ? 0.0 : (double) recallHits / recallTotal;
            return new CategoryScore(round(precision), round(recall));
        }

        /**
         * Feature 304 (T005a): THE single definition of "this site received its ideal target".
         *
         * <p>Extracted from {@link #score(List)}, which now calls it, so the export and the committed
         * baseline can never drift apart by scoring the same site two subtly different ways. Strictly
         * an {@code EMITS_LINK} notion: a correct <i>absence</i> at a {@code NO_LINK_*} site is a
         * different kind of success and is not an ideal-target hit — folding the two together is
         * exactly what would inflate Axis A's numerator.
         */
        boolean idealTargetHit(GroundTruthCallsite site) {
            return site.expectation() == Expectation.EMITS_LINK
                    && attributedLinks(site).stream()
                            .anyMatch(l -> l.targetId().endsWith(site.expectedTargetIdSuffix()));
        }

        private List<Link> attributedLinks(GroundTruthCallsite site) {
            String wantKind = site.callKind() == CallKind.CONSTRUCTOR ? "constructor" : "method";
            List<Link> hits = new ArrayList<>();
            for (Link link : callsLinks) {
                if (!sourceMatches(link, site.sourceIdSuffix())) {
                    continue;
                }
                Object kind = link.fields().get("callKind");
                if (wantKind.equals(String.valueOf(kind))) {
                    hits.add(link);
                }
            }
            return hits;
        }

        private static boolean sourceMatches(Link link, String sourceIdSuffix) {
            return link.sourceId().endsWith(sourceIdSuffix);
        }

        Map<String, Integer> strategyMix() {
            return strategyMix(link -> true);
        }

        /** Feature 304 (T025): the same mix over a subset of links, for partitioned attribution. */
        Map<String, Integer> strategyMix(java.util.function.Predicate<Link> include) {
            Map<String, Integer> mix = new TreeMap<>();
            for (Link link : callsLinks) {
                if (include.test(link)) {
                    mix.merge(String.valueOf(link.fields().get("resolutionStrategy")), 1, Integer::sum);
                }
            }
            return mix;
        }

        Map<Confidence, Integer> confidenceMix() {
            return confidenceMix(link -> true);
        }

        Map<Confidence, Integer> confidenceMix(java.util.function.Predicate<Link> include) {
            Map<Confidence, Integer> mix = new LinkedHashMap<>();
            for (Link link : callsLinks) {
                if (include.test(link)) {
                    mix.merge(link.confidence(), 1, Integer::sum);
                }
            }
            return mix;
        }

        Map<String, Integer> diagnosticCounts() {
            List<String> tracked = List.of(
                    "java.call_resolution_fallback", "java.ambiguous_call_reference",
                    "java.call_receiver_unresolved", "java.external_dependency_target");
            Map<String, Integer> counts = new TreeMap<>();
            for (Diagnostic d : diagnostics) {
                if (tracked.contains(d.code())) {
                    counts.merge(d.code(), 1, Integer::sum);
                }
            }
            return counts;
        }

        String signature() {
            StringBuilder sb = new StringBuilder();
            for (Category category : categories()) {
                CategoryScore s = score(category);
                sb.append(category).append('=').append(s.precision()).append('/').append(s.recall()).append(';');
            }
            sb.append("strat=").append(strategyMix()).append(';');
            Map<String, Integer> confByName = new TreeMap<>();
            confidenceMix().forEach((band, count) -> confByName.put(band.name(), count));
            sb.append("conf=").append(confByName);
            sb.append(";diag=").append(diagnosticCounts());
            return sb.toString();
        }

        String render() {
            StringBuilder sb = new StringBuilder("\n=== 117 Java Callsite Ground-Truth Scorecard ===\n");
            sb.append("-- per-category precision/recall --\n");
            for (Category category : categories()) {
                CategoryScore s = score(category);
                sb.append(String.format("  %-24s prec=%.3f recall=%.3f%n", category, s.precision(), s.recall()));
            }
            sb.append("-- strategy mix -- ").append(strategyMix()).append('\n');
            sb.append("-- confidence mix -- ").append(confidenceMix()).append('\n');
            sb.append("-- diagnostic counts -- ").append(diagnosticCounts()).append('\n');
            return sb.toString();
        }

        private static double round(double value) {
            return Math.round(value * 1000.0) / 1000.0;
        }
    }
}
