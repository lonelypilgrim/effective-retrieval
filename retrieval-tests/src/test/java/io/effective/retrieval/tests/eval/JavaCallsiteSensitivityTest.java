package io.effective.retrieval.tests.eval;

import io.effective.retrieval.tests.eval.CallsiteAnswerKey.CallKind;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.Category;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.Expectation;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.GroundTruthCallsite;
import io.effective.retrieval.tests.eval.JavaCallsiteGroundTruthHarnessTest.CallsiteScorer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 117 (082+J) — sensitivity proof (FR-007, SC-003): the per-category metric is FALSIFIABLE.
 * A deliberately wrong expected target, a wrong overload, or an injected silently-dropped expected
 * edge MUST lower a computed metric below its baseline. If the scorer were self-referential (scoring
 * emitted links against themselves) none of these would change the score — these tests prove it is
 * scored against the ground truth.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JavaCallsiteSensitivityTest {

    private CallsiteScorer scorer;

    @BeforeAll
    void index() throws IOException {
        Path root = Files.createTempDirectory("117-callsite-sensitivity-");
        CallsiteFixtureLoader.Loaded loaded = CallsiteFixtureLoader.loadInto(root);
        this.scorer = new CallsiteScorer(loaded.snapshot(), loaded.manifest().diagnostics());
    }

    @Test
    void baselineFieldReceiverIsPerfectBeforeMutation() {
        // Sanity anchor: the un-mutated FIELD_RECEIVER site scores 1.0/1.0 (the value we will break).
        CallsiteScorer.CategoryScore base = scorer.score(realFieldReceiverSite());
        assertThat(base.precision()).isEqualTo(1.0);
        assertThat(base.recall()).isEqualTo(1.0);
    }

    @Test
    void wrongTargetLowersPrecisionAndRecallBelowBaseline() {
        // Mutate the FIELD_RECEIVER ground truth to a DIFFERENT real project method. The emitted link
        // (Battery#charge) no longer matches the (wrong) expectation -> precision and recall drop.
        GroundTruthCallsite mutated = new GroundTruthCallsite("field-receiver-wrong",
                Category.FIELD_RECEIVER, "EngineUser#viaField()", CallKind.METHOD,
                Expectation.EMITS_LINK, "com.example.gt.Engine#start()");
        CallsiteScorer.CategoryScore score = scorer.score(List.of(mutated));
        assertThat(score.precision()).as("wrong target precision").isLessThan(1.0).isEqualTo(0.0);
        assertThat(score.recall()).as("wrong target recall").isLessThan(1.0).isEqualTo(0.0);
    }

    @Test
    void wrongOverloadLowersPrecisionBelowBaseline() {
        // OVERLOAD_DIFF_ARITY truly resolves to add(int,int). Mutate the expectation to the sibling
        // overload add(int,int,int): the emitted link no longer matches -> precision drops to 0.
        GroundTruthCallsite mutated = new GroundTruthCallsite("overload-wrong",
                Category.OVERLOAD_DIFF_ARITY, "OverloadUser#diffArity()", CallKind.METHOD,
                Expectation.EMITS_LINK, "com.example.gt.Calculator#add(int,int,int)");
        CallsiteScorer.CategoryScore score = scorer.score(List.of(mutated));
        assertThat(score.precision()).as("wrong overload precision").isEqualTo(0.0);
        assertThat(score.recall()).as("wrong overload recall").isEqualTo(0.0);
    }

    @Test
    void injectedDroppedEdgeLowersRecallBelowOne() {
        // Inject an EMITS_LINK expectation for a target the resolver never emits from this source
        // (a simulated silently-dropped real edge). The real site (charge) still matches, so the
        // category recall over BOTH sites is 0.5 < 1.0.
        GroundTruthCallsite real = realFieldReceiverSite().get(0);
        GroundTruthCallsite dropped = new GroundTruthCallsite("field-receiver-dropped",
                Category.FIELD_RECEIVER, "EngineUser#viaField()", CallKind.METHOD,
                Expectation.EMITS_LINK, "com.example.gt.Battery#nonExistentMethod()");
        CallsiteScorer.CategoryScore score = scorer.score(List.of(real, dropped));
        assertThat(score.recall()).as("recall with one dropped edge").isLessThan(1.0).isEqualTo(0.5);
    }

    @Test
    void spuriousLinkOnAbsenceSiteLowersScore() {
        // Re-label the EXTERNAL_RECEIVER site's enclosing source to one that DOES emit a method link
        // (viaField). An absence expectation against a source that emitted a link -> not a correct
        // absence -> precision and recall drop to 0.
        GroundTruthCallsite mutated = new GroundTruthCallsite("external-spurious",
                Category.EXTERNAL_RECEIVER, "EngineUser#viaField()", CallKind.METHOD,
                Expectation.NO_LINK_EXTERNAL, null);
        CallsiteScorer.CategoryScore score = scorer.score(List.of(mutated));
        assertThat(score.precision()).as("spurious-link precision").isEqualTo(0.0);
        assertThat(score.recall()).as("spurious-link recall").isEqualTo(0.0);
    }

    // ---- Feature 304 (T026 / FR-015): falsifiability over the NEW categories -------------------

    @Test
    void fluentChainBaselineIsPerfectBeforeMutation() {
        // Anchor for the mutation below. FLUENT_CHAIN is the one new category the resolver reaches,
        // so it is the only one whose recall can be shown to FALL.
        CallsiteScorer.CategoryScore base = scorer.score(siteFor(Category.FLUENT_CHAIN));
        assertThat(base.recall()).isEqualTo(1.0);
    }

    @Test
    void wrongTargetOnANewCategoryLowersRecallBelowBaseline() {
        // The target must be a real project method the chain never calls. Naming an INTERMEDIATE hop
        // (ChainMiddle#next) would still "hit": all three of the chain's links are attributed to this
        // one source method, so any of them satisfies the suffix match.
        GroundTruthCallsite mutated = new GroundTruthCallsite("fluent-chain-wrong",
                Category.FLUENT_CHAIN, "FluentChainUser#viaFluentChain()", CallKind.METHOD,
                Expectation.EMITS_LINK, "com.example.gt.Battery#charge()");

        CallsiteScorer.CategoryScore score = scorer.score(List.of(mutated));

        assertThat(score.recall()).as("wrong target on FLUENT_CHAIN").isLessThan(1.0).isEqualTo(0.0);
    }

    @Test
    void aZeroScoringNewCategoryIsAnHONESTGiveUpRatherThanAWrongEdge() {
        // GENERIC_TYPE_ARGUMENT_RECEIVER scores 0.0/0.0. That alone does not say WHY, and the two
        // possible reasons matter to a binder's business case: emitting nothing is a recall gap a
        // binder closes cheaply, while emitting a WRONG edge is a precision defect that also corrupts
        // downstream traversal. Re-labelling the site as an expected ABSENCE distinguishes them —
        // it scores 1.0 only if the resolver truly emitted no link.
        GroundTruthCallsite asAbsence = new GroundTruthCallsite("generic-type-arg-as-absence",
                Category.GENERIC_TYPE_ARGUMENT_RECEIVER, "GenericArgumentUser#viaTypeArgument()",
                CallKind.METHOD, Expectation.NO_LINK_UNRESOLVED, null);

        CallsiteScorer.CategoryScore score = scorer.score(List.of(asAbsence));

        assertThat(score.recall())
                .as("no link leaked at the generic-type-argument site — it gave up honestly")
                .isEqualTo(1.0);
    }

    @Test
    void theDiscriminatingOverloadEmitsAWrongEdgeRatherThanGivingUp() {
        // The counterpart of the test above, and the more expensive failure mode. The receiver here IS
        // typed (`router` is a Router field), so the resolver does not give up — it cannot choose
        // between two same-arity overloads and emits an edge anyway. Scored as an expected absence the
        // site therefore FAILS, which is the proof that a link leaked.
        GroundTruthCallsite asAbsence = new GroundTruthCallsite("discriminating-overload-as-absence",
                Category.OVERLOAD_SAME_ARITY_DISCRIMINATING,
                "DiscriminatingOverloadUser#viaDiscriminatingOverload()", CallKind.METHOD,
                Expectation.NO_LINK_UNRESOLVED, null);

        CallsiteScorer.CategoryScore score = scorer.score(List.of(asAbsence));

        assertThat(score.recall())
                .as("a link WAS emitted at the discriminating-overload site, just not the ideal one")
                .isEqualTo(0.0);
    }

    private List<GroundTruthCallsite> siteFor(Category category) {
        return CallsiteAnswerKey.entries().stream().filter(s -> s.category() == category).toList();
    }

    private List<GroundTruthCallsite> realFieldReceiverSite() {
        return CallsiteAnswerKey.entries().stream()
                .filter(s -> s.category() == Category.FIELD_RECEIVER).toList();
    }
}
