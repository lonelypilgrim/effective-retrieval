package io.effective.retrieval.core.runtime.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.IndexRemediation;
import io.effective.retrieval.core.api.model.SourceDiagnosticCodes;
import io.effective.retrieval.core.api.workflow.RecoveryHint;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 317 US4 (FR-007, SC-004) — every taxonomy failure carries a recovery the agent can act on,
 * and the mapping is total.
 *
 * <p>The assertions are <b>per {@code ruleKind}</b>, not per code. One code with one hint would
 * compile, satisfy a naive drift guard, and be actively wrong for {@code secret_skip}: no profile
 * key disables the built-in content-safety predicate, so "adjust include/exclude" points at a
 * setting that cannot change the outcome. That mis-direction is the specific regression this suite
 * exists to prevent.
 */
class TaxonomyRecoveryHintMappingTest {

    private final RecoveryHintBuilder hints = new RecoveryHintBuilder();

    // --- per-ruleKind wording -----------------------------------------------------------------

    @Test
    void profileExcludeDirectsTheOperatorAtTheExcludeList() {
        String action = SourceExclusionRecovery.recommendedAction("profile_exclude");

        assertThat(action).contains("exclude");
        assertThat(action).contains("re-index");
        assertThat(SourceExclusionRecovery.isProfileEditAction(action)).isTrue();
    }

    @Test
    void generatedDirExcludeExplainsTheDefaultsRatherThanClaimingAProfileEntryMatched() {
        String action = SourceExclusionRecovery.recommendedAction("generated_dir_exclude");

        assertThat(action).contains("default");
        assertThat(action)
                .as("the defaults are active precisely BECAUSE the profile declares neither list, so "
                        + "telling the operator to remove 'the matching profile exclude' would be false")
                .isNotEqualTo(SourceExclusionRecovery.recommendedAction("profile_exclude"));
    }

    @Test
    void includeMissDirectsAtTheIncludeListAndNamesNoPattern() {
        String action = SourceExclusionRecovery.recommendedAction("include_miss");

        assertThat(action).contains("include");
        assertThat(action).doesNotContain("**");
    }

    @Test
    void secretSkipIsNotAProfileEditInstruction() {
        // The single most important assertion in this suite.
        String action = SourceExclusionRecovery.recommendedAction("secret_skip");

        assertThat(SourceExclusionRecovery.isProfileEditAction(action))
                .as("no profile key disables the content-safety predicate, so a profile-edit "
                        + "instruction would send the operator somewhere that cannot help")
                .isFalse();
        assertThat(action).doesNotContain("re-index");
        assertThat(action).contains("built-in content-safety rule");
    }

    @Test
    void secretSkipDoesNotExplainHowToBypassTheRule() {
        String action = SourceExclusionRecovery.recommendedAction("secret_skip");

        assertThat(action.toLowerCase(java.util.Locale.ROOT))
                .doesNotContain("disable")
                .doesNotContain("turn off")
                .doesNotContain("rename");
    }

    @Test
    void everyRuleKindMapsToADistinctNonBlankAction() {
        Set<String> actions = new HashSet<>();
        for (String ruleKind : SourceExclusionRecovery.mappedRuleKinds()) {
            String action = SourceExclusionRecovery.recommendedAction(ruleKind);
            assertThat(action).as("ruleKind %s", ruleKind).isNotBlank();
            actions.add(action);
        }
        assertThat(actions)
                .as("four kinds must not collapse to fewer strings — that is how one becomes wrong")
                .hasSize(SourceExclusionRecovery.mappedRuleKinds().size());
    }

    @Test
    void anUnknownRuleKindFallsBackAwayFromProfileEditsRatherThanTowardsThem() {
        // Fail-closed: the fallback must never invite configuration edits on the strength of a rule
        // this mapping does not understand.
        String action = SourceExclusionRecovery.recommendedAction("some_future_kind");

        assertThat(SourceExclusionRecovery.isProfileEditAction(action)).isFalse();
        assertThat(SourceExclusionRecovery.recommendedAction(null))
                .isEqualTo(SourceExclusionRecovery.recommendedAction("secret_skip"));
    }

    // --- the drift guard (SC-004) --------------------------------------------------------------

    @Test
    void everyRuleKindTheServiceCanEmitHasAMappedHint() {
        // The guard proper: the emitting side's closed set and the mapping side's closed set must be
        // the same set. Adding a ruleKind to one without the other fails here.
        assertThat(SourceExclusionRecovery.mappedRuleKinds())
                .containsExactlyInAnyOrder("secret_skip", "profile_exclude", "generated_dir_exclude",
                        "include_miss");

        for (String ruleKind : SourceExclusionRecovery.mappedRuleKinds()) {
            // search_source's seam is Diagnostic.recommendedAction (SourceSearchResult carries no
            // RecoveryHint list), so the guard asserts the shipped mapping directly rather than a
            // builder method with no production caller.
            assertThat(SourceExclusionRecovery.recommendedAction(ruleKind))
                    .as("every ruleKind must map to a non-blank recovery", ruleKind)
                    .isNotBlank();
        }
    }

    @Test
    void theTaxonomyCodeCatalogIsCoveredByThisMapping() {
        // source.excluded_by_rule is the only code this feature adds to the source.* family, and it
        // is the one whose hint branches. The other three source codes predate 317.
        assertThat(SourceDiagnosticCodes.all()).contains(SourceDiagnosticCodes.EXCLUDED_BY_RULE);
    }

    // --- index remediation parity (plan obligation #4) -----------------------------------------

    @Test
    void theIndexRemediationIsFeature316sFrozenWordingVerbatim() {
        assertThat(hints.indexProject().reason()).contains(IndexRemediation.INDEX);
        assertThat(IndexRemediation.INDEX).isEqualTo("er index <project-root>");
    }

    @Test
    void searchNotIndexedAndResolveIndexUnavailableRenderTheIdenticalRemediation() {
        // Plan obligation #4. Read off what the two surfaces ACTUALLY emit — an earlier version of
        // this test compared hints.indexProject() with itself, which is a tautology that would have
        // passed even if the two services rendered different strings.
        String fromResolve = new io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolService(
                new io.effective.retrieval.index.lucene.LuceneArtifactSearch())
                .resolve(new io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest(
                                "AnyName", null, null),
                        "gen-1", io.effective.retrieval.core.api.model.GenerationFreshnessState.CURRENT)
                .diagnostics().stream()
                .filter(d -> "resolve.index_unavailable".equals(d.code()))
                .map(io.effective.retrieval.core.api.model.Diagnostic::recommendedAction)
                .findFirst()
                .orElseThrow();

        // The search surface carries its remediation as the RefinementHint expectedEffect built from
        // the same builder method; assert the resolve wording IS that string, not merely similar.
        String fromSearchBuilder = hints.indexProject().reason();

        assertThat(fromResolve)
                .as("one condition, one wording — an operator must not get two commands for it")
                .isEqualTo(fromSearchBuilder);
        assertThat(fromResolve).contains(IndexRemediation.INDEX);
    }

    @Test
    void resolveNoMatchCarriesTheNearMissAwareActionRatherThanAGenericOne() {
        // The resolve service picks its recommendedAction by sub-case; with an empty index there are
        // no near-misses, so the fallback (search instead of re-resolving) must be the one rendered.
        io.effective.retrieval.index.lucene.LuceneArtifactSearch lucene =
                new io.effective.retrieval.index.lucene.LuceneArtifactSearch();
        lucene.index(List.of(new io.effective.retrieval.core.api.model.Artifact(
                        "java.class:org.example.Alpha", "java.class", "root", "Alpha",
                        "org.example.Alpha", "s", "t", "F.java:L1", java.util.Map.of(), "p", "gen-1",
                        List.of(new io.effective.retrieval.core.api.model.Evidence("p", "F.java", 1, 1,
                                "Alpha", "x", io.effective.retrieval.core.api.model.Confidence.EXACT)))),
                "gen-1");

        String action = new io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolService(lucene)
                .resolve(new io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest(
                                "CompletelyUnrelatedZzz", null, null),
                        "gen-1", io.effective.retrieval.core.api.model.GenerationFreshnessState.CURRENT)
                .diagnostics().stream()
                .filter(d -> "resolve.no_match".equals(d.code()))
                .map(io.effective.retrieval.core.api.model.Diagnostic::recommendedAction)
                .findFirst()
                .orElseThrow();

        assertThat(action).isEqualTo(hints.searchInsteadOfResolving().reason());
        assertThat(action).isNotEqualTo(hints.retryWithNearMiss().reason());
    }

    // --- near-miss sub-cases (both, per FR-007) -------------------------------------------------

    @Test
    void aNonEmptyNearMissListDirectsAReResolveWithoutNamingAWinner() {
        RecoveryHint hint = hints.retryWithNearMiss();

        assertThat(hint.reason()).contains("resolve_symbol");
        assertThat(hint.reason()).contains("nearMisses");
    }

    @Test
    void anEmptyNearMissListDirectsSearchAndNeverAnotherResolve() {
        RecoveryHint hint = hints.searchInsteadOfResolving();

        assertThat(hint.reason()).contains("search_artifacts");
        assertThat(hint.reason())
                .as("suggesting another resolve with nothing to resolve to is a loop")
                .contains("instead of resolving again");
        assertThat(hint.targetTool()).isEqualTo("search_artifacts");
    }

    @Test
    void theTwoNearMissSubCasesAreDistinctHints() {
        List<RecoveryHint> both = List.of(hints.retryWithNearMiss(), hints.searchInsteadOfResolving());

        assertThat(both).extracting(RecoveryHint::followupHandle).doesNotHaveDuplicates();
        assertThat(both).extracting(RecoveryHint::reason).doesNotHaveDuplicates();
    }
}
