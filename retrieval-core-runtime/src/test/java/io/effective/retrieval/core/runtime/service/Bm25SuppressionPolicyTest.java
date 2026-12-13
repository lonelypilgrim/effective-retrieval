package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 133: pure-policy unit matrix for {@link Bm25SuppressionPolicy}. Exact assertions on
 * suppress/retain/cap/opt-in/mixed-phase/tokenization/determinism — no index, no IO.
 */
class Bm25SuppressionPolicyTest {

    private final Bm25SuppressionPolicy policy = new Bm25SuppressionPolicy();

    // ── empty / non-BM25 pass-through ─────────────────────────────────────────

    @Test
    void emptyInputIsUnchangedAndNotSuppressed() {
        Bm25SuppressionPolicy.SuppressionResult result = policy.apply(List.of(), "anything", false);
        assertThat(result.results()).isEmpty();
        assertThat(result.suppressed()).isFalse();
        assertThat(result.droppedCount()).isZero();
    }

    @Test
    void anyNonBm25RowLeavesMembershipUntouchedButDemotesBm25Confidence() {
        // A mixed set (EXACT + BM25) is trusted for MEMBERSHIP (FR-006/INV-3): nothing is dropped. But
        // feature 289 (FR-001/FR-004) honestly re-bands a co-existing BM25 row's confidence to HEURISTIC
        // — it must not keep reporting the matched artifact's intrinsic EXACT band.
        RankedResult exact = row("java.method:com.acme.Foo#bar()", "bar", "com.acme.Foo#bar()",
                MatchPhase.EXACT, Confidence.EXACT);
        RankedResult bm25 = row("java.method:com.acme.Other#zzz()", "zzz", "com.acme.Other#zzz()",
                MatchPhase.BM25, Confidence.EXACT);
        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(exact, bm25), "nonexistentquery", false);
        assertThat(result.suppressed()).isFalse();
        assertThat(result.droppedCount()).isZero();
        assertThat(result.results()).extracting(RankedResult::artifactId)
                .containsExactly(exact.artifactId(), bm25.artifactId());
        assertThat(result.results().get(0).confidence()).isEqualTo(Confidence.EXACT);
        // Feature 289: the BM25 row no longer keeps its intrinsic band — re-banded to HEURISTIC.
        assertThat(result.results().get(1).confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    // ── all-BM25 default suppression ──────────────────────────────────────────

    @Test
    void allBm25WithZeroSupportSuppressesToEmpty() {
        RankedResult a = row("java.method:org.openmrs.api.UserService#authorizeUser()", "authorizeUser",
                "org.openmrs.api.UserService#authorizeUser()", MatchPhase.BM25, Confidence.EXACT);
        RankedResult b = row("java.method:org.openmrs.api.UserService#hasPrivilege()", "hasPrivilege",
                "org.openmrs.api.UserService#hasPrivilege()", MatchPhase.BM25, Confidence.INFERRED);
        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(a, b), "NoSuchOpenmrsMethodXYZ", false);
        assertThat(result.results()).isEmpty();
        assertThat(result.suppressed()).isTrue();
        assertThat(result.droppedCount()).isEqualTo(2);
        assertThat(result.floored()).isFalse();
    }

    // ── Feature 295: recall floor ─────────────────────────────────────────────

    @Test
    void recallFloorKeepsDroppedRowsCappedWhenWouldBeEmpty() {
        RankedResult a = row("java.method:org.openmrs.api.UserService#authorizeUser()", "authorizeUser",
                "org.openmrs.api.UserService#authorizeUser()", MatchPhase.BM25, Confidence.EXACT);
        RankedResult b = row("java.method:org.openmrs.api.UserService#hasPrivilege()", "hasPrivilege",
                "org.openmrs.api.UserService#hasPrivilege()", MatchPhase.BM25, Confidence.INFERRED);
        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(a, b), "NoSuchOpenmrsMethodXYZ", false, true);
        assertThat(result.results()).extracting(RankedResult::artifactId)
                .containsExactly(a.artifactId(), b.artifactId());
        assertThat(result.results()).extracting(RankedResult::rank).containsExactly(1, 2);
        assertThat(result.results()).allSatisfy(r ->
                assertThat(r.confidence()).isEqualTo(Confidence.HEURISTIC));
        assertThat(result.floored()).isTrue();
        assertThat(result.suppressed()).isFalse();
        assertThat(result.droppedCount()).isZero();
    }

    @Test
    void recallFloorIsNoOpWhenSurvivorsExist() {
        RankedResult unsupported = row("java.method:org.openmrs.api.UserService#authorizeUser()",
                "authorizeUser", "org.openmrs.api.UserService#authorizeUser()", MatchPhase.BM25, Confidence.EXACT);
        RankedResult supported = row("java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)",
                "savePatient", "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)",
                MatchPhase.BM25, Confidence.EXACT);
        List<RankedResult> input = List.of(unsupported, supported);
        Bm25SuppressionPolicy.SuppressionResult off =
                policy.apply(input, "savePatient", false, false);
        Bm25SuppressionPolicy.SuppressionResult on =
                policy.apply(input, "savePatient", false, true);
        assertThat(on.results()).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(off.results().stream().map(RankedResult::artifactId).toList());
        assertThat(on.results()).extracting(RankedResult::rank)
                .containsExactlyElementsOf(off.results().stream().map(RankedResult::rank).toList());
        assertThat(on.floored()).isFalse();
        assertThat(on.suppressed()).isEqualTo(off.suppressed());
        assertThat(on.droppedCount()).isEqualTo(off.droppedCount());
    }

    @Test
    void recallFloorFalseIsByteIdentical() {
        RankedResult a = row("java.method:org.openmrs.api.UserService#authorizeUser()", "authorizeUser",
                "org.openmrs.api.UserService#authorizeUser()", MatchPhase.BM25, Confidence.EXACT);
        Bm25SuppressionPolicy.SuppressionResult threeArg =
                policy.apply(List.of(a), "NoSuchOpenmrsMethodXYZ", false);
        Bm25SuppressionPolicy.SuppressionResult fourArgFalse =
                policy.apply(List.of(a), "NoSuchOpenmrsMethodXYZ", false, false);
        assertThat(threeArg.results()).isEmpty();
        assertThat(fourArgFalse.results()).isEmpty();
        assertThat(threeArg.suppressed()).isTrue();
        assertThat(fourArgFalse.suppressed()).isTrue();
        assertThat(threeArg.droppedCount()).isEqualTo(1);
        assertThat(fourArgFalse.droppedCount()).isEqualTo(1);
        assertThat(threeArg.floored()).isFalse();
        assertThat(fourArgFalse.floored()).isFalse();
    }

    @Test
    void recallFloorInertOnAnchoredBranch() {
        RankedResult exact = row("java.method:com.acme.Foo#bar()", "bar", "com.acme.Foo#bar()",
                MatchPhase.EXACT, Confidence.EXACT);
        RankedResult bm25 = row("java.method:com.acme.Other#zzz()", "zzz", "com.acme.Other#zzz()",
                MatchPhase.BM25, Confidence.EXACT);
        Bm25SuppressionPolicy.SuppressionResult off =
                policy.apply(List.of(exact, bm25), "nonexistentquery", false, false);
        Bm25SuppressionPolicy.SuppressionResult on =
                policy.apply(List.of(exact, bm25), "nonexistentquery", false, true);
        assertThat(on.results()).isEqualTo(off.results());
        assertThat(on.floored()).isFalse();
        assertThat(on.suppressed()).isEqualTo(off.suppressed());
        assertThat(on.droppedCount()).isEqualTo(off.droppedCount());
    }

    @Test
    void recallFloorInertOnEmptyInput() {
        Bm25SuppressionPolicy.SuppressionResult result = policy.apply(List.of(), "anything", false, true);
        assertThat(result.results()).isEmpty();
        assertThat(result.floored()).isFalse();
        assertThat(result.suppressed()).isFalse();
        assertThat(result.droppedCount()).isZero();
    }

    @Test
    void allBm25MixedSupportKeepsOnlySupportedReRankedAndCapped() {
        // Query "savePatient": only the savePatient row shares a whole name token; the auth row does not.
        RankedResult unsupported = row("java.method:org.openmrs.api.UserService#authorizeUser()",
                "authorizeUser", "org.openmrs.api.UserService#authorizeUser()", MatchPhase.BM25, Confidence.EXACT);
        RankedResult supported = row("java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)",
                "savePatient", "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)",
                MatchPhase.BM25, Confidence.EXACT, 0.42);  // non-1.0 so the score-preservation check is load-bearing
        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(unsupported, supported), "savePatient", false);
        assertThat(result.results()).extracting(RankedResult::artifactId)
                .containsExactly(supported.artifactId());
        assertThat(result.suppressed()).isTrue();
        assertThat(result.droppedCount()).isEqualTo(1);
        // Survivor is capped to HEURISTIC (was EXACT) and re-ranked to 1.
        assertThat(result.results().get(0).confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(result.results().get(0).rank()).isEqualTo(1);
        // Score is NOT rewritten (only confidence is capped).
        assertThat(result.results().get(0).score()).isEqualTo(0.42);
    }

    // ── all-BM25 opt-in ───────────────────────────────────────────────────────

    @Test
    void optInReturnsAllBm25RowsCappedToHeuristicAndNotSuppressed() {
        RankedResult a = row("java.method:org.openmrs.api.UserService#authorizeUser()", "authorizeUser",
                "org.openmrs.api.UserService#authorizeUser()", MatchPhase.BM25, Confidence.EXACT);
        RankedResult b = row("java.method:org.openmrs.api.UserService#hasPrivilege()", "hasPrivilege",
                "org.openmrs.api.UserService#hasPrivilege()", MatchPhase.BM25, Confidence.INFERRED);
        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(a, b), "NoSuchOpenmrsMethodXYZ", true);
        assertThat(result.results()).hasSize(2);
        assertThat(result.suppressed()).isFalse();
        assertThat(result.droppedCount()).isZero();
        assertThat(result.results()).allSatisfy(r ->
                assertThat(r.confidence()).isEqualTo(Confidence.HEURISTIC));
        assertThat(result.results()).extracting(RankedResult::rank).containsExactly(1, 2);
    }

    // ── tokenization ──────────────────────────────────────────────────────────

    @Test
    void significantQueryTokensDropsSubTwoCharTokens() {
        assertThat(policy.significantQueryTokens("a")).isEmpty();
        assertThat(policy.significantQueryTokens("  ")).isEmpty();
        // single-letter constituents (x) are dropped; >=2 kept.
        assertThat(policy.significantQueryTokens("xRay")).contains("ray").doesNotContain("x");
    }

    @Test
    void significantQueryTokensSplitsMultiWordQueryPerWordWithoutSpacePseudoToken() {
        // I-2: expandQuery (not split) — no space-containing pseudo-token leaks in.
        assertThat(policy.significantQueryTokens("save patient"))
                .contains("save", "patient")
                .noneMatch(t -> t.contains(" "));
    }

    @Test
    void supportPredicateUsesWholeTokenEqualityNotSubstring() {
        RankedResult row = row("java.method:com.acme.Foo#savePatient(Patient)", "savePatient",
                "com.acme.Foo#savePatient(Patient)", MatchPhase.BM25, Confidence.EXACT);
        // whole token "patient" supports; substring-only "pat" does not.
        assertThat(policy.hasQueryTokenSupport(row, policy.significantQueryTokens("patient"))).isTrue();
        assertThat(policy.hasQueryTokenSupport(row, policy.significantQueryTokens("pat"))).isFalse();
    }

    @Test
    void packageSegmentsDoNotProvideSupport() {
        // Query token "openmrs" matches a PACKAGE segment but not the simple name ⇒ unsupported.
        RankedResult row = row("java.method:org.openmrs.api.UserService#authorizeUser()", "authorizeUser",
                "org.openmrs.api.UserService#authorizeUser()", MatchPhase.BM25, Confidence.EXACT);
        assertThat(policy.hasQueryTokenSupport(row, policy.significantQueryTokens("openmrs"))).isFalse();
    }

    @Test
    void fullyQualifiedParameterTypesNeitherGrantNorStealSupport() {
        // qualifiedName carries a FULLY-QUALIFIED param type. The declaring type + member must still be
        // credited, and the parameter's package segment must NOT grant support (FR-008, post-impl #1).
        RankedResult row = row("java.method:com.acme.Foo#bar(org.openmrs.Patient)", "bar",
                "com.acme.Foo#bar(org.openmrs.Patient)", MatchPhase.BM25, Confidence.EXACT);
        // declaring type "Foo" and member "bar" are credited
        assertThat(policy.hasQueryTokenSupport(row, policy.significantQueryTokens("Foo"))).isTrue();
        assertThat(policy.hasQueryTokenSupport(row, policy.significantQueryTokens("bar"))).isTrue();
        // the parameter type's package ("openmrs") and simple name ("Patient") do NOT grant support
        assertThat(policy.hasQueryTokenSupport(row, policy.significantQueryTokens("openmrs"))).isFalse();
        assertThat(policy.hasQueryTokenSupport(row, policy.significantQueryTokens("Patient"))).isFalse();
    }

    // ── determinism ───────────────────────────────────────────────────────────

    @Test
    void suppressionIsDeterministicAcrossInputOrder() {
        RankedResult a = row("java.method:com.acme.A#savePatient()", "savePatient",
                "com.acme.A#savePatient()", MatchPhase.BM25, Confidence.EXACT);
        RankedResult b = row("java.method:com.acme.B#savePatient()", "savePatient",
                "com.acme.B#savePatient()", MatchPhase.BM25, Confidence.EXACT);
        List<RankedResult> forward = List.of(a, b);
        List<RankedResult> reversed = new ArrayList<>(forward);
        Collections.reverse(reversed);
        Bm25SuppressionPolicy.SuppressionResult f = policy.apply(forward, "savePatient", false);
        Bm25SuppressionPolicy.SuppressionResult r = policy.apply(reversed, "savePatient", false);
        // The policy preserves the input order it is given (ranking is the search path's concern); it does
        // not re-sort, so each input order yields its own contiguous re-rank — assert that explicitly.
        assertThat(f.results()).extracting(RankedResult::artifactId)
                .containsExactly(a.artifactId(), b.artifactId());
        assertThat(r.results()).extracting(RankedResult::artifactId)
                .containsExactly(b.artifactId(), a.artifactId());
        assertThat(f.results()).extracting(RankedResult::rank).containsExactly(1, 2);
        assertThat(r.results()).extracting(RankedResult::rank).containsExactly(1, 2);
    }

    // ── Feature 137: kind-gate (US1) + distinctive-token (US2) refinements ──────

    @Test
    void nonCodeKindIsNeverSuppressedEvenWithoutNameSupport() {
        // US1: a liquibase.changeset content match is all-BM25 with no name support, but is content-matched
        // and must be RETAINED (the rows 022/060 recall regression).
        RankedResult changeset = rowWithKind(
                "liquibase.changeset:db/global.xml::adam:add-gp", "add-gp",
                "db/global.xml::adam:add-gp", MatchPhase.BM25, Confidence.EXACT, 1.0, "liquibase.changeset");
        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(changeset), "global_property", false);
        assertThat(result.suppressed()).isFalse();
        assertThat(result.results()).extracting(RankedResult::artifactId)
                .containsExactly(changeset.artifactId());
        // Still capped HEURISTIC (133 honesty contract for an all-BM25 row).
        assertThat(result.results().get(0).confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void codeRowSupportedOnlyByAGenericTokenIsDropped() {
        // US2: query "NoSuchOpenmrsMethodXYZ" shares only the generic token "method" with the candidate
        // name → not distinctive → unsupported → dropped.
        RankedResult method = row("java.method:com.acme.X#methodNameEndsWithClassName",
                "methodNameEndsWithClassName", "com.acme.X#methodNameEndsWithClassName",
                MatchPhase.BM25, Confidence.EXACT);
        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(method), "NoSuchOpenmrsMethodXYZ", false);
        assertThat(result.results()).isEmpty();
        assertThat(result.suppressed()).isTrue();
    }

    @Test
    void codeRowWithADistinctiveTokenIsKept() {
        RankedResult method = row("java.method:com.acme.X#savePatient", "savePatient",
                "com.acme.X#savePatient", MatchPhase.BM25, Confidence.EXACT);
        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(method), "savePatient", false);
        assertThat(result.results()).extracting(RankedResult::artifactId).containsExactly(method.artifactId());
        assertThat(result.suppressed()).isFalse();
    }

    @Test
    void nullKindRowIsNonSuppressible() {
        RankedResult unknown = rowWithKind("x:y", "irrelevant", "irrelevant",
                MatchPhase.BM25, Confidence.EXACT, 1.0, null);
        Bm25SuppressionPolicy.SuppressionResult result = policy.apply(List.of(unknown), "nonsense", false);
        assertThat(result.suppressed()).isFalse();
        assertThat(result.results()).hasSize(1);
    }

    @Test
    void distinctiveQueryTokensDropGenericConstituentsButKeepWholeCompoundTokens() {
        // Whole compound token survives even though its split constituents are generic (over-suppression
        // boundary): "getName" → {getname} distinctive; get/name dropped.
        assertThat(policy.distinctiveQueryTokens("getName")).contains("getname")
                .doesNotContain("get", "name");
        assertThat(policy.distinctiveQueryTokens("savePatient")).contains("savepatient", "save", "patient");
        // A single generic word has NO distinctive token.
        assertThat(policy.distinctiveQueryTokens("method")).isEmpty();
    }

    @Test
    void singleGenericWordQuerySuppressesCodeRows() {
        // Documented accepted edge: a literal one-generic-word search ("name") has no distinctive token, so
        // an all-BM25 java row whose name contains "name" is suppressed by default (opt-in recovers).
        RankedResult method = row("java.method:com.acme.X#getName", "getName", "com.acme.X#getName",
                MatchPhase.BM25, Confidence.EXACT);
        Bm25SuppressionPolicy.SuppressionResult result = policy.apply(List.of(method), "name", false);
        assertThat(result.results()).isEmpty();
        assertThat(result.suppressed()).isTrue();
    }

    @Test
    void mixedKindAllBm25SetSuppressesPerRow() {
        // T-1: one changeset (kept), one generic-only java method (dropped), one distinctive java method
        // (kept) — all in one all-BM25 call.
        RankedResult changeset = rowWithKind("liquibase.changeset:db.xml::a:save", "save",
                "db.xml::a:save", MatchPhase.BM25, Confidence.EXACT, 1.0, "liquibase.changeset");
        RankedResult genericOnly = row("java.method:com.acme.X#methodHelper", "methodHelper",
                "com.acme.X#methodHelper", MatchPhase.BM25, Confidence.EXACT);
        RankedResult distinctive = row("java.method:com.acme.Y#savePatient", "savePatient",
                "com.acme.Y#savePatient", MatchPhase.BM25, Confidence.EXACT);
        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(changeset, genericOnly, distinctive), "savePatient method", false);

        assertThat(result.suppressed()).isTrue();
        assertThat(result.droppedCount()).isEqualTo(1);
        assertThat(result.results()).extracting(RankedResult::artifactId)
                .containsExactly(changeset.artifactId(), distinctive.artifactId());
        assertThat(result.results()).extracting(RankedResult::rank).containsExactly(1, 2);
        assertThat(result.results()).allSatisfy(r -> assertThat(r.confidence()).isEqualTo(Confidence.HEURISTIC));
    }

    @Test
    void isSuppressibleKindAllowsOnlyCodePrefixes() {
        assertThat(Bm25SuppressionPolicy.isSuppressibleKind("java.method")).isTrue();
        assertThat(Bm25SuppressionPolicy.isSuppressibleKind("test.junit.method")).isTrue();
        assertThat(Bm25SuppressionPolicy.isSuppressibleKind("liquibase.changeset")).isFalse();
        assertThat(Bm25SuppressionPolicy.isSuppressibleKind("db.table")).isFalse();
        assertThat(Bm25SuppressionPolicy.isSuppressibleKind(null)).isFalse();
    }

    private static RankedResult row(String id, String name, String qualifiedName, MatchPhase phase,
            Confidence confidence) {
        return row(id, name, qualifiedName, phase, confidence, 1.0);
    }

    private static RankedResult row(String id, String name, String qualifiedName, MatchPhase phase,
            Confidence confidence, double score) {
        // Feature 137: kind now gates suppression — derive a suppressible code kind from the id prefix
        // (e.g. "java.method:..." → "java.method") so these rows stay suppression-eligible.
        String kind = id.contains(":") ? id.substring(0, id.indexOf(':')) : "java.method";
        return rowWithKind(id, name, qualifiedName, phase, confidence, score, kind);
    }

    private static RankedResult rowWithKind(String id, String name, String qualifiedName, MatchPhase phase,
            Confidence confidence, double score, String kind) {
        return rowWithKind(id, name, qualifiedName, phase, confidence, score, kind, null);
    }

    private static RankedResult rowWithKind(String id, String name, String qualifiedName, MatchPhase phase,
            Confidence confidence, double score, String kind, String role) {
        RankedResult base = new RankedResult(id, id, name, qualifiedName, phase, 1, score, List.of("searchableText"),
                "src/" + name + ".java", true, "explanation", confidence, List.of(),
                kind, null, null, null);
        return role == null ? base : base.withRole(role);
    }

    private static int indexOfArtifactId(List<RankedResult> results, String artifactId) {
        for (int index = 0; index < results.size(); index++) {
            if (artifactId.equals(results.get(index).artifactId())) {
                return index;
            }
        }
        return -1;
    }

    // ── Feature 296: message-bundle role demoter ─────────────────────────────

    @Test
    void messageBundleSunkAndCappedWhenHigherValueCoMatchExists() {
        RankedResult anchor = row("java.class:com.acme.DatabaseConfig", "DatabaseConfig",
                "com.acme.DatabaseConfig", MatchPhase.EXACT, Confidence.EXACT);
        RankedResult runtime = rowWithKind("config.property:db.driver", "db.driver", "db.driver",
                MatchPhase.BM25, Confidence.INFERRED, 1.0, "config.property", "runtime-config");
        RankedResult i18nA = rowWithKind("config.property:GUI_SQL_A", "GUI_SQL_A", "GUI_SQL_A",
                MatchPhase.BM25, Confidence.EXACT, 0.95, "config.property",
                io.effective.retrieval.core.api.model.ConfigPropertyRoles.MESSAGE_BUNDLE);
        RankedResult i18nB = rowWithKind("config.property:GUI_SQL_B", "GUI_SQL_B", "GUI_SQL_B",
                MatchPhase.BM25, Confidence.INFERRED, 0.9, "config.property",
                io.effective.retrieval.core.api.model.ConfigPropertyRoles.MESSAGE_BUNDLE);
        List<RankedResult> input = List.of(i18nA, runtime, i18nB, anchor);

        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(input, "database driver", false, false, true);

        assertThat(result.results()).extracting(RankedResult::artifactId).endsWith(
                i18nA.artifactId(), i18nB.artifactId());
        assertThat(result.results().subList(0, 2)).extracting(RankedResult::role)
                .doesNotContain(io.effective.retrieval.core.api.model.ConfigPropertyRoles.MESSAGE_BUNDLE);
        assertThat(result.results().subList(result.results().size() - 2, result.results().size()))
                .allSatisfy(r -> assertThat(r.confidence()).isEqualTo(Confidence.HEURISTIC));
    }

    @Test
    void messageBundleUntouchedWhenNoHigherValueCoMatch() {
        RankedResult onlyA = rowWithKind("config.property:GUI_ONLY", "GUI_ONLY", "GUI_ONLY",
                MatchPhase.BM25, Confidence.EXACT, 1.0, "config.property",
                io.effective.retrieval.core.api.model.ConfigPropertyRoles.MESSAGE_BUNDLE);
        RankedResult onlyB = rowWithKind("config.property:GUI_OTHER", "GUI_OTHER", "GUI_OTHER",
                MatchPhase.BM25, Confidence.INFERRED, 0.8, "config.property",
                io.effective.retrieval.core.api.model.ConfigPropertyRoles.MESSAGE_BUNDLE);
        List<RankedResult> input = List.of(onlyA, onlyB);

        Bm25SuppressionPolicy.SuppressionResult demoteOn =
                policy.apply(input, "GUI_ONLY", false, false, true);
        Bm25SuppressionPolicy.SuppressionResult demoteOff =
                policy.apply(input, "GUI_ONLY", false, false, false);

        assertThat(demoteOn.results()).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(
                        demoteOff.results().stream().map(RankedResult::artifactId).toList());
        assertThat(demoteOn.results()).extracting(RankedResult::confidence)
                .containsExactlyElementsOf(
                        demoteOff.results().stream().map(RankedResult::confidence).toList());
    }

    @Test
    void roleDemoteFalseSkipsSink() {
        RankedResult anchor = row("java.class:com.acme.DriverConfig", "DriverConfig", "com.acme.DriverConfig",
                MatchPhase.EXACT, Confidence.EXACT);
        RankedResult runtime = rowWithKind("config.property:db.driver", "db.driver", "db.driver",
                MatchPhase.BM25, Confidence.INFERRED, 1.0, "config.property", "runtime-config");
        RankedResult i18n = rowWithKind("config.property:GUI_KEY", "GUI_KEY", "GUI_KEY", MatchPhase.BM25,
                Confidence.EXACT, 0.95, "config.property",
                io.effective.retrieval.core.api.model.ConfigPropertyRoles.MESSAGE_BUNDLE);
        List<RankedResult> input = List.of(i18n, runtime, anchor);

        Bm25SuppressionPolicy.SuppressionResult off =
                policy.apply(input, "anything", false, false, false);
        Bm25SuppressionPolicy.SuppressionResult on =
                policy.apply(input, "anything", false, false, true);

        assertThat(off.results()).hasSize(3);
        assertThat(on.results()).hasSize(3);
        assertThat(indexOfArtifactId(off.results(), i18n.artifactId()))
                .isLessThan(indexOfArtifactId(off.results(), runtime.artifactId()));
        assertThat(indexOfArtifactId(on.results(), runtime.artifactId()))
                .isLessThan(indexOfArtifactId(on.results(), i18n.artifactId()));
    }

    @Test
    void nullRoleRowsNeverDemoted() {
        RankedResult anchor = row("java.class:com.acme.AppConfig", "AppConfig", "com.acme.AppConfig",
                MatchPhase.EXACT, Confidence.EXACT);
        RankedResult noRole = rowWithKind("config.property:plain.key", "plain.key", "plain.key",
                MatchPhase.BM25, Confidence.INFERRED, 1.0, "config.property", null);
        RankedResult i18n = rowWithKind("config.property:GUI_KEY", "GUI_KEY", "GUI_KEY", MatchPhase.BM25,
                Confidence.EXACT, 0.95, "config.property",
                io.effective.retrieval.core.api.model.ConfigPropertyRoles.MESSAGE_BUNDLE);
        List<RankedResult> input = List.of(i18n, noRole, anchor);

        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(input, "anything", false, false, true);

        assertThat(result.results()).hasSize(3);
        assertThat(indexOfArtifactId(result.results(), noRole.artifactId()))
                .isLessThan(indexOfArtifactId(result.results(), i18n.artifactId()));
        assertThat(result.results().stream().filter(r -> noRole.artifactId().equals(r.artifactId()))
                .findFirst().orElseThrow().role()).isNull();
    }

    @Test
    void messageBundleUntouchedWhenAllPeersAreHeuristic() {
        RankedResult mb = rowWithKind("config.property:GUI_X", "GUI_X", "GUI_X", MatchPhase.BM25,
                Confidence.EXACT, 1.0, "config.property",
                io.effective.retrieval.core.api.model.ConfigPropertyRoles.MESSAGE_BUNDLE);
        RankedResult peer = rowWithKind("config.property:other.key", "other.key", "other.key",
                MatchPhase.BM25, Confidence.HEURISTIC, 0.7, "config.property", "runtime-config");
        List<RankedResult> input = List.of(mb, peer);

        Bm25SuppressionPolicy.SuppressionResult demoteOn =
                policy.apply(input, "GUI", false, false, true);
        Bm25SuppressionPolicy.SuppressionResult demoteOff =
                policy.apply(input, "GUI", false, false, false);

        assertThat(demoteOn.results()).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(
                        demoteOff.results().stream().map(RankedResult::artifactId).toList());
    }
}
