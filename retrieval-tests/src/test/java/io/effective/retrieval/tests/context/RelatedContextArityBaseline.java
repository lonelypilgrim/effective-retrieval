package io.effective.retrieval.tests.context;

import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.tests.eval.ScorecardFixtureLoader;
import java.util.List;
import java.util.function.Function;

/**
 * Feature 335 (T001) — the fixed request corpus behind the pre-change byte-identity oracle (spec SC-002,
 * FR-005(a)).
 *
 * <p><b>Why this class exists separately from the test that uses it.</b> SC-002's oracle is a capture of the
 * <i>pre-change</i> build, and a capture is only as trustworthy as the corpus it ranged over. Holding that
 * corpus in one place — rather than inline in the capture routine — is what lets the comparison run over
 * provably the same set the capture did. A corpus that could drift between capture and comparison would turn
 * a byte-identity claim into a claim about whichever cases both runs happened to share.
 *
 * <p><b>Arity is pinned to 20 everywhere.</b> {@code maxArtifacts = 20} makes the assembler's computed seed
 * arity {@code max(5, 20) = 20}, which is exactly what the pre-feature production wiring served
 * ({@code RetrievalControls.defaults().maxResults()}). Without that pin the oracle would conflate the kind
 * pushdown with the arity fix, and FR-005 requires those two claims to be reported separately.
 *
 * <p>The cases are the prompt/seed set the existing related-context suite already exercises
 * ({@code RelatedContextUnderstandGoldenTest}, {@code ChangeSurfaceIdentityTest},
 * {@code BudgetPackingOmittedTest}, {@code RelatedContextEdgeCasesTest}, {@code RelatedContextMcpCliParityTest}),
 * plus the seeded and thin-prompt shapes, so "the full existing related-context test corpus" in SC-002 is an
 * enumerated set rather than a hopeful phrase.
 */
final class RelatedContextArityBaseline {

    /** The pre-feature effective seed arity: {@code RetrievalControls.defaults().maxResults()}. */
    static final int PINNED_MAX_ARTIFACTS = 20;

    private RelatedContextArityBaseline() {
    }

    /**
     * One baseline case: a stable file name plus a builder that may consult fixture-derived constants
     * (a supplied seed id is only known after the fixture is indexed).
     */
    record Case(String name, Function<ScorecardFixtureLoader.Loaded, RelatedContextRequest> request) {
    }

    static List<Case> cases() {
        return List.of(
                plain("understand-loadfoo", "understand loadFoo"),
                plain("understand-loadfoo-and-related", "understand loadFoo and everything related"),
                plain("understand-how-loadfoo-works", "understand how loadFoo works"),
                plain("safely-change-loadfoo", "safely change loadFoo"),
                plain("change-the-invoice-table", "change the invoice table"),
                plain("bare-loadfoo", "loadFoo"),
                plain("nonsense-prompt", "zzqqxv nonexistent gibberish token"),
                new Case("supplied-seed-loadfoo", loaded -> base("understand loadFoo")
                        .seedArtifactIds(List.of(loaded.constants().fooLoadFoo())).build()),
                new Case("supplied-seed-thin-prompt", loaded -> base(" .")
                        .seedArtifactIds(List.of(loaded.constants().fooLoadFoo())).build()),
                new Case("unknown-seed", loaded -> base("understand loadFoo")
                        .seedArtifactIds(List.of("java.method:does.not.Exist#nope()")).build()));
    }

    private static Case plain(String name, String prompt) {
        return new Case(name, loaded -> base(prompt).build());
    }

    private static RelatedContextRequest.Builder base(String prompt) {
        return RelatedContextRequest.builder(prompt).maxArtifacts(PINNED_MAX_ARTIFACTS);
    }
}
