package io.effective.retrieval.core.runtime.source;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.SourceDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.GeneratedDirExcludes;
import io.effective.retrieval.core.runtime.workflow.SourceExclusionRecovery;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 317 US1 (FR-004, FR-005, FR-009) — {@code search_source} names the indexing-scope rule
 * that removed a file, instead of returning an empty result indistinguishable from "no such code".
 *
 * <p>Every assertion here is on the observable diagnostic: the code, the {@code ruleKind}, and the
 * {@code rule} glob (or its deliberate absence). The four rule kinds are a closed set and each gets
 * its own scenario, because a single "exclusion happened" assertion would pass against an
 * implementation that reports the wrong kind — which is exactly what makes the diagnostic useless.
 */
class SourceContentSearchExcludedByRuleTest {

    @TempDir
    Path projectRoot;

    private final SourceContentSearchService service = new SourceContentSearchService();

    // --- profile_exclude (US1 AC1 · SC-001) --------------------------------------------------

    @Test
    void profileExcludedFileNamesTheRuleKindAndTheExactGlob() throws IOException {
        write("retrieval-profile.yml", "exclude:\n  - \"vendor/**\"\n");
        write("vendor/Excluded.java", "class Excluded { String token = \"needle\"; }");
        write("src/Included.java", "class Included { String token = \"needle\"; }");

        SourceSearchResult result = service.search(projectRoot, narrowedTo("vendor/"));

        assertThat(result.hits()).isEmpty();
        Diagnostic diagnostic = only(result);
        assertThat(diagnostic.code()).isEqualTo(SourceDiagnosticCodes.EXCLUDED_BY_RULE);
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(diagnostic.details()).containsEntry("ruleKind", "profile_exclude");
        assertThat(diagnostic.details()).containsEntry("rule", "vendor/**");
        assertThat(diagnostic.producer()).isEqualTo(SourceDiagnosticCodes.PRODUCER);
    }

    @Test
    void profileExcludedResultIsNotLabelledOnlyScopeEmpty() throws IOException {
        // SC-001's second half: 0% of runs may report the generic empty as the sole explanation.
        write("retrieval-profile.yml", "exclude:\n  - \"vendor/**\"\n");
        write("vendor/Excluded.java", "needle");

        SourceSearchResult result = service.search(projectRoot, narrowedTo("vendor/"));

        assertThat(codes(result)).containsExactly(SourceDiagnosticCodes.EXCLUDED_BY_RULE);
        assertThat(codes(result)).doesNotContain(SourceDiagnosticCodes.SCOPE_EMPTY);
    }

    // --- generated_dir_exclude (US1 AC2) -----------------------------------------------------

    @Test
    void defaultsActiveGeneratedDirNamesTheDefaultGlob() throws IOException {
        // No profile include/exclude at all → GeneratedDirExcludes.defaultsActive() is true and the
        // effective exclude list is the shipped default set, not an operator's.
        write("target/Generated.java", "class Generated { String token = \"needle\"; }");

        SourceSearchResult result = service.search(projectRoot, narrowedTo("target/"));

        assertThat(result.hits()).isEmpty();
        Diagnostic diagnostic = only(result);
        assertThat(diagnostic.code()).isEqualTo(SourceDiagnosticCodes.EXCLUDED_BY_RULE);
        assertThat(diagnostic.details()).containsEntry("ruleKind", "generated_dir_exclude");
        assertThat(GeneratedDirExcludes.DEFAULT_GENERATED_DIR_EXCLUDES)
                .as("the reported glob must be one the shipped default set actually contains")
                .contains((String) diagnostic.details().get("rule"));
    }

    @Test
    void generatedDirKindIsNotReportedAsProfileExclude() throws IOException {
        // The two exclude kinds are mutually exclusive by construction (selectionFor binds exactly
        // one list), so mislabelling here would tell an operator to edit a profile entry that does
        // not exist.
        write("target/Generated.java", "needle");

        SourceSearchResult result = service.search(projectRoot, narrowedTo("target/"));

        assertThat(only(result).details()).containsEntry("ruleKind", "generated_dir_exclude");
        assertThat(only(result).details()).doesNotContainEntry("ruleKind", "profile_exclude");
    }

    // --- include_miss with >= 2 include patterns (US1 AC5 · plan obligation #3) ---------------

    @Test
    void includeMissReportsNoRuleStringEvenWithSeveralIncludePatterns() throws IOException {
        // TWO include globs deliberately: a single-pattern fixture passes whether `rule` is
        // correctly absent or wrongly set to "the only include", so it cannot detect the defect.
        write("retrieval-profile.yml", "include:\n  - \"src/main/**\"\n  - \"src/test/**\"\n");
        write("docs/Guide.java", "class Guide { String token = \"needle\"; }");

        SourceSearchResult result = service.search(projectRoot, narrowedTo("docs/"));

        assertThat(result.hits()).isEmpty();
        Diagnostic diagnostic = only(result);
        assertThat(diagnostic.code()).isEqualTo(SourceDiagnosticCodes.EXCLUDED_BY_RULE);
        assertThat(diagnostic.details()).containsEntry("ruleKind", "include_miss");
        assertThat(diagnostic.details())
                .as("no single include pattern rejected the path, so naming one would be a fabrication")
                .doesNotContainKey("rule");
    }

    // --- secret_skip (US1 AC6 · FR-009) ------------------------------------------------------

    @Test
    void secretSkipNamesOnlyTheRuleKindAndNeverThePath() throws IOException {
        // ProjectProfileLoader.shouldExclude matches the substring "secret" in the normalized path.
        write("config/secret-store.properties", "password=needle");

        SourceSearchResult result = service.search(projectRoot, narrowedTo("config/"));

        assertThat(result.hits()).isEmpty();
        Diagnostic diagnostic = only(result);
        assertThat(diagnostic.code()).isEqualTo(SourceDiagnosticCodes.EXCLUDED_BY_RULE);
        assertThat(diagnostic.details()).containsEntry("ruleKind", "secret_skip");
        assertThat(diagnostic.details())
                .as("the secret-skip predicate is a substring test, not a glob — there is no rule to name")
                .doesNotContainKey("rule");
    }

    @Test
    void secretSkipNeverDisclosesTheMatchedFileName() throws IOException {
        write("config/secret-store.properties", "password=needle");

        SourceSearchResult result = service.search(projectRoot, narrowedTo("config/"));
        Diagnostic diagnostic = only(result);

        // The caller supplied "config/" and nothing more. Confirming that a file named
        // "secret-store.properties" exists would turn an operator diagnostic into a disclosure
        // surface (ROADMAP #112), so no rendered field may contain it.
        String rendered = diagnostic.message() + "|" + diagnostic.recommendedAction() + "|"
                + diagnostic.details() + "|" + diagnostic.sourceLocation();
        assertThat(rendered).doesNotContain("secret-store");
        assertThat(rendered).doesNotContain("secret-store.properties");
        assertThat(diagnostic.affectedArtifactIds()).isEmpty();
    }

    // --- collision order (US1 AC7 · plan obligation #1) --------------------------------------

    @Test
    void secretSkipWinsWhenAnExcludeGlobAlsoMatches() throws IOException {
        // Both rules reject this file. Production short-circuits secretSkip first in the `||`, and
        // the reported kind must mirror that rather than report whichever is found first.
        write("retrieval-profile.yml", "exclude:\n  - \"vendor/**\"\n");
        write("vendor/secret-token.txt", "needle");

        SourceSearchResult result = service.search(projectRoot, narrowedTo("vendor/"));

        Diagnostic diagnostic = only(result);
        assertThat(diagnostic.details()).containsEntry("ruleKind", "secret_skip");
        assertThat(diagnostic.details())
                .as("exactly one ruleKind is reported — not both")
                .doesNotContainKey("rule");
    }

    // --- proof rule (US1 AC8 · plan obligation #2) -------------------------------------------

    @Test
    void narrowingThatMatchesAnExcludeButSelectsNoExistingFileStaysScopeEmpty() throws IOException {
        // The exclude glob is active and the narrowing targets it — but nothing is on disk there.
        // Claiming an exclusion would be inferring from the rule set rather than reporting an
        // observed rejection, which is the failure mode this feature exists to remove.
        write("retrieval-profile.yml", "exclude:\n  - \"vendor/**\"\n");
        write("src/Included.java", "needle");

        SourceSearchResult result = service.search(projectRoot, narrowedTo("vendor/"));

        assertThat(result.hits()).isEmpty();
        assertThat(codes(result)).containsExactly(SourceDiagnosticCodes.SCOPE_EMPTY);
        assertThat(codes(result)).doesNotContain(SourceDiagnosticCodes.EXCLUDED_BY_RULE);
    }

    // --- honest empty (US1 AC4) --------------------------------------------------------------

    @Test
    void narrowingToANonExistentPathWithNoMatchingRuleStaysScopeEmpty() throws IOException {
        write("src/Included.java", "needle");

        SourceSearchResult result = service.search(projectRoot, narrowedTo("no/such/dir/"));

        assertThat(codes(result)).containsExactly(SourceDiagnosticCodes.SCOPE_EMPTY);
    }

    @Test
    void scannedFilesThatSimplyDoNotContainTheQueryReportNoDiagnosticAtAll() throws IOException {
        // Files WERE in scope and WERE scanned; the query just is not there. That is the honest
        // content miss and must not be dressed up as either an exclusion or a scope problem.
        write("src/Included.java", "class Included {}");

        SourceSearchResult result = service.search(projectRoot, narrowedTo("src/"));

        assertThat(result.hits()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    // --- success path is untouched (US1 AC3 · FR-008) ----------------------------------------

    @Test
    void anIncludedFileStillReturnsItsHitAndNoTaxonomyDiagnostic() throws IOException {
        write("retrieval-profile.yml", "exclude:\n  - \"vendor/**\"\n");
        write("vendor/Excluded.java", "needle");
        write("src/Included.java", "class Included { String token = \"needle\"; }");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("needle"));

        assertThat(result.hits()).hasSize(1);
        assertThat(result.hits().get(0).path()).isEqualTo("src/Included.java");
        assertThat(result.total()).isEqualTo(1);
        assertThat(result.diagnostics())
                .as("a successful search gains no additive diagnostic (FR-008)")
                .isEmpty();
    }

    @Test
    void anUnnarrowedSearchNeverClaimsAnExclusion() throws IOException {
        // Without narrowing the caller asked about the whole selected set, so excluded files are
        // simply out of scope by design — reporting each one would be noise, not honesty.
        write("retrieval-profile.yml", "exclude:\n  - \"vendor/**\"\n");
        write("vendor/Excluded.java", "needle");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("needle"));

        assertThat(result.hits()).isEmpty();
        assertThat(codes(result)).doesNotContain(SourceDiagnosticCodes.EXCLUDED_BY_RULE);
    }

    // --- determinism -------------------------------------------------------------------------

    @Test
    void theReportedRuleIsStableAcrossRunsWhenTwoDIFFERENTGlobsReject() throws IOException {
        // Files.walk order is not guaranteed, so "the first rejection encountered" would be
        // non-deterministic. The fixture uses TWO DIFFERENT globs so the reported `rule` genuinely
        // depends on which rejection wins — an earlier version used one glob over three files, which
        // reported the same details whichever won and would have passed against a fully
        // walk-order-dependent implementation.
        write("retrieval-profile.yml", "exclude:\n  - \"vendor/a/**\"\n  - \"vendor/b/**\"\n");
        write("vendor/a/A.java", "needle");
        write("vendor/b/B.java", "needle");

        Diagnostic first = only(service.search(projectRoot, narrowedTo("vendor/")));
        assertThat(first.details()).containsEntry("ruleKind", "profile_exclude");
        // Both kinds tie at one rejection each, so the path tie-break decides: vendor/a/A.java.
        assertThat(first.details()).containsEntry("rule", "vendor/a/**");

        for (int run = 0; run < 5; run++) {
            Diagnostic repeat = only(service.search(projectRoot, narrowedTo("vendor/")));
            assertThat(repeat.details()).isEqualTo(first.details());
            assertThat(repeat.code()).isEqualTo(first.code());
        }
    }

    // --- cross-file winner (final-review Critical) --------------------------------------------

    @Test
    void aLoneSecretSkipDoesNotOutrankManyProfileExcludesAcrossDifferentFiles() throws IOException {
        // The Critical the final review found. `shouldExclude` matches `.pem`/`.key`/`secret`/`.env`,
        // so one stray certificate under an excluded tree used to outrank every other rejection and
        // tell the caller the cause was "NOT project configuration" — when it was exactly that, and
        // the one actionable fix (widen or remove the glob) was suppressed.
        write("retrieval-profile.yml", "exclude:\n  - \"vendor/**\"\n");
        write("vendor/A.java", "needle");
        write("vendor/B.java", "needle");
        write("vendor/C.java", "needle");
        write("vendor/certs/test.pem", "needle");

        Diagnostic diagnostic = only(service.search(projectRoot, narrowedTo("vendor/")));

        assertThat(diagnostic.details())
                .as("three profile_exclude rejections outnumber one secret_skip")
                .containsEntry("ruleKind", "profile_exclude");
        assertThat(diagnostic.details()).containsEntry("rule", "vendor/**");
        assertThat(diagnostic.recommendedAction())
                .as("the caller's problem IS project configuration, so the remedy must say so")
                .isEqualTo(SourceExclusionRecovery.recommendedAction("profile_exclude"));
    }

    @Test
    void secretSkipStillWinsWhenItIsTheOnlyKindPresent() throws IOException {
        // The other half of the fix: a narrowing whose rejections are all secret-shaped must still
        // report secret_skip, so the majority rule cannot silently disable that classification.
        write("config/secret-one.properties", "needle");
        write("config/secret-two.properties", "needle");

        Diagnostic diagnostic = only(service.search(projectRoot, narrowedTo("config/")));

        assertThat(diagnostic.details()).containsEntry("ruleKind", "secret_skip");
        assertThat(SourceExclusionRecovery.isProfileEditAction(diagnostic.recommendedAction())).isFalse();
    }

    @Test
    void secretSkipWinsTheTieBreakWhenKindsAreEquallyRepresented() throws IOException {
        // One of each: counts tie, so RULE_KIND_ORDER decides and secret_skip is first. This pins
        // that the fix demoted secret_skip from "always wins" to "wins ties", not to "never wins".
        write("retrieval-profile.yml", "exclude:\n  - \"vendor/**\"\n");
        write("vendor/A.java", "needle");
        write("vendor/key.pem", "needle");

        Diagnostic diagnostic = only(service.search(projectRoot, narrowedTo("vendor/")));

        assertThat(diagnostic.details()).containsEntry("ruleKind", "secret_skip");
    }

    // --- FR-007 recovery, asserted on the LIVE envelope ---------------------------------------
    // The mapping is covered in isolation by TaxonomyRecoveryHintMappingTest; these assert that the
    // emitting path actually attaches it, so a rewiring cannot regress FR-007 while that suite stays
    // green.

    @Test
    void profileExcludeCarriesTheProfileEditRecoveryOnTheLiveEnvelope() throws IOException {
        write("retrieval-profile.yml", "exclude:\n  - \"vendor/**\"\n");
        write("vendor/Excluded.java", "needle");

        Diagnostic diagnostic = only(service.search(projectRoot, narrowedTo("vendor/")));

        assertThat(diagnostic.recommendedAction())
                .isEqualTo(SourceExclusionRecovery.recommendedAction("profile_exclude"));
        assertThat(SourceExclusionRecovery.isProfileEditAction(diagnostic.recommendedAction())).isTrue();
    }

    @Test
    void generatedDirExcludeCarriesItsOwnRecoveryOnTheLiveEnvelope() throws IOException {
        write("target/Generated.java", "needle");

        Diagnostic diagnostic = only(service.search(projectRoot, narrowedTo("target/")));

        assertThat(diagnostic.recommendedAction())
                .isEqualTo(SourceExclusionRecovery.recommendedAction("generated_dir_exclude"));
        assertThat(diagnostic.recommendedAction())
                .isNotEqualTo(SourceExclusionRecovery.recommendedAction("profile_exclude"));
    }

    @Test
    void includeMissCarriesTheIncludeRecoveryOnTheLiveEnvelope() throws IOException {
        write("retrieval-profile.yml", "include:\n  - \"src/main/**\"\n  - \"src/test/**\"\n");
        write("docs/Guide.java", "needle");

        Diagnostic diagnostic = only(service.search(projectRoot, narrowedTo("docs/")));

        assertThat(diagnostic.recommendedAction())
                .isEqualTo(SourceExclusionRecovery.recommendedAction("include_miss"));
    }

    @Test
    void secretSkipNeverCarriesAProfileEditRecoveryOnTheLiveEnvelope() throws IOException {
        // The regression this whole branch exists to prevent, asserted where it actually ships: no
        // profile key disables the content-safety predicate, so a profile-edit instruction here
        // would send an operator to a setting that cannot change the outcome.
        write("config/secret-store.properties", "password=needle");

        Diagnostic diagnostic = only(service.search(projectRoot, narrowedTo("config/")));

        assertThat(diagnostic.recommendedAction())
                .isEqualTo(SourceExclusionRecovery.recommendedAction("secret_skip"));
        assertThat(SourceExclusionRecovery.isProfileEditAction(diagnostic.recommendedAction()))
                .as("secret_skip must never be given a profile-edit remedy")
                .isFalse();
    }

    // --- helpers -----------------------------------------------------------------------------

    private static SourceSearchRequest narrowedTo(String pathPrefix) {
        return new SourceSearchRequest("needle",
                SourceSearchRequest.DEFAULT_MAX_RESULTS,
                SourceSearchRequest.DEFAULT_MAX_RESPONSE_SIZE,
                SourceSearchRequest.DEFAULT_MAX_CONTEXT_LINES,
                SourceSearchRequest.DEFAULT_MAX_LINE_LENGTH,
                pathPrefix, null, null);
    }

    private static Diagnostic only(SourceSearchResult result) {
        assertThat(result.diagnostics()).hasSize(1);
        return result.diagnostics().get(0);
    }

    private static java.util.List<String> codes(SourceSearchResult result) {
        return result.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private void write(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
