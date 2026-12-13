package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 119 — integration coverage of field-aware method-discovery ranking over the real Lucene
 * index. Asserts exact ranks/scores/explanations for the headline scenarios and the edge matrix.
 */
class LuceneArtifactSearchMethodRankingTest {

    // ===== canonical OpenMRS-flavored four-candidate fixture =====

    private static final String IFACE = "java.method:org.openmrs.api.PatientService#savePatient(Patient)";
    private static final String DAO = "java.method:org.openmrs.api.db.PatientDAO#savePatient(Patient)";
    private static final String HIB =
            "java.method:org.openmrs.api.db.hibernate.HibernatePatientDAO#savePatient(Patient)";
    private static final String IMPL =
            "java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)";

    private static List<Artifact> fourMethods() {
        return new ArrayList<>(List.of(
                method(IFACE, "org.openmrs.api.PatientService#savePatient(Patient)",
                        "api/src/main/java/org/openmrs/api/PatientService.java"),
                method(DAO, "org.openmrs.api.db.PatientDAO#savePatient(Patient)",
                        "api/src/main/java/org/openmrs/api/db/PatientDAO.java"),
                method(HIB, "org.openmrs.api.db.hibernate.HibernatePatientDAO#savePatient(Patient)",
                        "api/src/main/java/org/openmrs/api/db/hibernate/HibernatePatientDAO.java"),
                method(IMPL, "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)",
                        "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java")));
    }

    private static Artifact method(String id, String qualifiedName, String sourceLocation) {
        // searchableText carries the member token so the non-leading-token presence gate passes.
        return artifact(id, "java.method", "api", "savePatient", qualifiedName,
                "savePatient patient persistence", sourceLocation);
    }

    private static List<String> ids(List<RankedResult> results) {
        return results.stream().map(RankedResult::artifactId).toList();
    }

    private static RankedResult byId(List<RankedResult> results, String id) {
        return results.stream().filter(r -> r.artifactId().equals(id)).findFirst().orElseThrow();
    }

    // ===== T007 (US1): the three type+member queries select the matching declaration =====

    @Test
    void typeImplQueryRanksImplementationFirst() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(fourMethods(), "generation-119");

        List<RankedResult> results = search.search("PatientServiceImpl savePatient", "java.method",
                null, DEFAULT_CONTROLS);

        assertThat(ids(results)).first().isEqualTo(IMPL);
        RankedResult impl = results.get(0);
        assertThat(impl.matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(impl.score()).isCloseTo(0.98, within(1e-6));
        assertThat(impl.explanation()).contains("type EXACT").contains("member EXACT");
    }

    @Test
    void interfaceQueryRanksInterfaceFirstAndImplSecondViaPrefix() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(fourMethods(), "generation-119");

        List<RankedResult> results = search.search("PatientService savePatient", "java.method",
                null, DEFAULT_CONTROLS);

        assertThat(ids(results)).containsSubsequence(IFACE, IMPL);
        assertThat(byId(results, IFACE).score()).isCloseTo(0.98, within(1e-6)); // type EXACT
        assertThat(byId(results, IMPL).score()).isCloseTo(0.88, within(1e-6));  // type PREFIX
        assertThat(byId(results, IFACE).score()).isGreaterThan(byId(results, IMPL).score());
    }

    @Test
    void daoQueryRanksDaoFirstAndHibernateSecondViaContains() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(fourMethods(), "generation-119");

        List<RankedResult> results = search.search("PatientDAO savePatient", "java.method",
                null, DEFAULT_CONTROLS);

        assertThat(ids(results)).first().isEqualTo(DAO);
        assertThat(byId(results, DAO).score()).isCloseTo(0.98, within(1e-6));   // type EXACT
        assertThat(byId(results, HIB).score()).isCloseTo(0.78, within(1e-6));   // type CONTAINS
        assertThat(byId(results, DAO).score()).isGreaterThan(byId(results, HIB).score());
    }

    // ===== T008 (US1): substring-collision — exact-type beats prefix-type, distinct scores =====

    @Test
    void substringCollisionInterfaceExactBeatsImplPrefixWithDistinctScores() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(fourMethods(), "generation-119");

        List<RankedResult> results = search.search("PatientService savePatient", "java.method",
                null, DEFAULT_CONTROLS);

        assertThat(results.get(0).artifactId()).isEqualTo(IFACE);
        assertThat(byId(results, IFACE).score()).isNotEqualTo(byId(results, IMPL).score());
    }

    // ===== T011 (US2): non-OpenMRS no-tie — type-exact strictly above split-only =====

    @Test
    void splitOnlyCandidateNeverTiesTypeExactCandidate() {
        String other = "java.method:com.example.OtherService#savePatient(Patient)";
        String impl = "java.method:com.example.PatientServiceImpl#savePatient(Patient)";
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact(other, "java.method", "app", "savePatient",
                        "com.example.OtherService#savePatient(Patient)", "savePatient patient",
                        "src/main/java/com/example/OtherService.java"),
                artifact(impl, "java.method", "app", "savePatient",
                        "com.example.PatientServiceImpl#savePatient(Patient)", "savePatient patient",
                        "src/main/java/com/example/PatientServiceImpl.java")), "generation-119");

        List<RankedResult> results = search.search("PatientServiceImpl savePatient", "java.method",
                null, DEFAULT_CONTROLS);

        assertThat(results.get(0).artifactId()).isEqualTo(impl);
        assertThat(byId(results, impl).score()).isCloseTo(0.98, within(1e-6));
        assertThat(byId(results, other).score()).isCloseTo(0.58, within(1e-6)); // SPLIT_ONLY + member EXACT
        assertThat(byId(results, impl).score()).isGreaterThan(byId(results, other).score());
    }

    // ===== T012 (US2): type matches but member token missing → not promoted =====

    @Test
    void typeMatchButMissingMemberTokenIsNotPromoted() {
        String impl = "java.method:com.example.PatientServiceImpl#savePatient(Patient)";
        String other = "java.method:com.example.PatientServiceImpl#deletePatient(Patient)";
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact(impl, "java.method", "app", "savePatient",
                        "com.example.PatientServiceImpl#savePatient(Patient)", "savePatient patient",
                        "src/main/java/com/example/PatientServiceImpl.java"),
                // deletePatient: same type, but searchableText lacks "savePatient" → gate excludes it.
                artifact(other, "java.method", "app", "deletePatient",
                        "com.example.PatientServiceImpl#deletePatient(Patient)", "deletePatient patient removal",
                        "src/main/java/com/example/PatientServiceImpl.java")), "generation-119");

        List<RankedResult> results = search.search("PatientServiceImpl savePatient", "java.method",
                null, DEFAULT_CONTROLS);

        assertThat(ids(results)).contains(impl).doesNotContain(other);
    }

    // ===== T014 (US3): single-token path is not touched by the ladder =====

    @Test
    void singleTokenQueryDoesNotEngageTheFieldAwareLadder() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(fourMethods(), "generation-119");

        List<RankedResult> results = search.search("savePatient", "java.method", null, DEFAULT_CONTROLS);

        assertThat(results).hasSize(4);
        // all four share the exact name → exact-name tier (1.0), NOT the banded ladder.
        assertThat(results).allSatisfy(r -> {
            assertThat(r.score()).isCloseTo(1.0, within(1e-6));
            assertThat(r.explanation()).doesNotContain("field-aware");
        });
    }

    // ===== T018: overload, ambiguous leading token, snake/kebab, no-kind-filter, type-kind, ctor,
    //              leading-token-also-member, >2-token =====

    @Test
    void sameTypeOverloadsBothOutrankNonTypeMatchAndOrderByIdDeterministically() {
        String arity1 = "java.method:com.example.PatientServiceImpl#savePatient(Patient)";
        String arity2 = "java.method:com.example.PatientServiceImpl#savePatient(Patient,boolean)";
        String split = "java.method:com.example.OtherService#savePatient(Patient)";
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                methodApp(arity2, "com.example.PatientServiceImpl#savePatient(Patient,boolean)"),
                methodApp(arity1, "com.example.PatientServiceImpl#savePatient(Patient)"),
                methodApp(split, "com.example.OtherService#savePatient(Patient)")), "generation-119");

        List<RankedResult> results = search.search("PatientServiceImpl savePatient", "java.method",
                null, DEFAULT_CONTROLS);

        // both overloads at the same EXACT band, ordered by artifact id ascending, both above split.
        assertThat(ids(results)).containsExactly(arity1, arity2, split);
        assertThat(byId(results, arity1).score()).isCloseTo(byId(results, arity2).score(), within(1e-9));
        assertThat(byId(results, arity1).score()).isGreaterThan(byId(results, split).score());
    }

    @Test
    void ambiguousLeadingTokenExactTypeBeatsContainsType() {
        String exact = "java.method:com.example.PatientServiceImpl#savePatient(Patient)";
        String contains = "java.method:com.example.AbstractPatientServiceImpl#savePatient(Patient)";
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                methodApp(contains, "com.example.AbstractPatientServiceImpl#savePatient(Patient)"),
                methodApp(exact, "com.example.PatientServiceImpl#savePatient(Patient)")), "generation-119");

        List<RankedResult> results = search.search("PatientServiceImpl savePatient", "java.method",
                null, DEFAULT_CONTROLS);

        assertThat(ids(results)).containsExactly(exact, contains);
        assertThat(byId(results, exact).score()).isCloseTo(0.98, within(1e-6));   // EXACT
        assertThat(byId(results, contains).score()).isCloseTo(0.78, within(1e-6)); // CONTAINS
    }

    @Test
    void snakeCaseAndKebabCaseTypeTokensMatchTheSameSimpleTypeExactly() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(fourMethods(), "generation-119");

        for (String query : List.of("patient_service_impl savePatient", "patient-service-impl savePatient")) {
            List<RankedResult> results = search.search(query, "java.method", null, DEFAULT_CONTROLS);
            assertThat(results.get(0).artifactId()).as("query=%s", query).isEqualTo(IMPL);
            assertThat(byId(results, IMPL).score()).as("query=%s", query).isCloseTo(0.98, within(1e-6));
        }
    }

    @Test
    void moreThanTwoTokensUseFirstAsTypeLastAsMemberWithIntermediateGate() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(fourMethods(), "generation-119");

        // "persistence" is the intermediate gate token (present in searchableText), "savePatient" is
        // the final member token (member EXACT); token[0] still selects the impl by type.
        List<RankedResult> results = search.search("PatientServiceImpl persistence savePatient",
                "java.method", null, DEFAULT_CONTROLS);

        assertThat(results.get(0).artifactId()).isEqualTo(IMPL);
        assertThat(byId(results, IMPL).explanation()).contains("type EXACT").contains("member EXACT");
    }

    @Test
    void noKindFilterRanksMethodAboveSameTextOtherKindIncidentalMatch() {
        String method = "java.method:com.example.PatientServiceImpl#savePatient(Patient)";
        // a property whose searchableText incidentally contains the tokens but whose simple name does
        // not match the leading type token (so it lands in a lower band than the type-exact method).
        String property = "config.property:patient.save.enabled";
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact(method, "java.method", "app", "savePatient",
                        "com.example.PatientServiceImpl#savePatient(Patient)", "savePatient patient",
                        "src/main/java/com/example/PatientServiceImpl.java"),
                artifact(property, "config.property", "app", "patient.save.enabled",
                        "patient.save.enabled", "patientserviceimpl savePatient patient",
                        "src/main/resources/app.properties")), "generation-119");

        List<RankedResult> results = search.search("PatientServiceImpl savePatient", null, null,
                DEFAULT_CONTROLS);

        assertThat(results.get(0).artifactId()).isEqualTo(method);
        assertThat(byId(results, method).score()).isGreaterThan(byId(results, property).score());
    }

    @Test
    void typeKindCandidateIsBandedOnItsOwnSimpleNameNotCollapsed() {
        // a java.class whose name matches the leading token and whose searchableText carries the
        // member token: it must band on its own simple name (EXACT here), not fall to split/substring.
        String klass = "java.class:com.example.PatientServiceImpl";
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact(klass, "java.class", "app", "PatientServiceImpl",
                        "com.example.PatientServiceImpl", "PatientServiceImpl savePatient patient",
                        "src/main/java/com/example/PatientServiceImpl.java")), "generation-119");

        // leading token equals the class name → exact-name probe (1.0); assert it ranks and is PROBE.
        List<RankedResult> results = search.search("PatientServiceImpl savePatient", "java.class",
                null, DEFAULT_CONTROLS);
        assertThat(results.get(0).artifactId()).isEqualTo(klass);
        assertThat(results.get(0).matchPhase()).isEqualTo(MatchPhase.PROBE);

        // A query whose leading token is a PREFIX of the class simple name exercises the banded
        // type ladder for a no-`#` id (not the exact-name branch): PatientService → PREFIX band.
        List<RankedResult> prefix = search.search("PatientServ savePatient", "java.class", null,
                DEFAULT_CONTROLS);
        assertThat(prefix.get(0).artifactId()).isEqualTo(klass);
        assertThat(prefix.get(0).explanation()).contains("type PREFIX");
        // type PREFIX (0.85) + member NONE (the class name is not the member token) = 0.85.
        assertThat(prefix.get(0).score()).isCloseTo(0.85, within(1e-6));
    }

    @Test
    void constructorMemberOperandIsNameNotInitSegment() {
        String ctor = "java.constructor:com.example.PatientServiceImpl#<init>(Patient)";
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact(ctor, "java.constructor", "app", "PatientServiceImpl",
                        "com.example.PatientServiceImpl#<init>(Patient)", "PatientServiceImpl patient",
                        "src/main/java/com/example/PatientServiceImpl.java")), "generation-119");

        // The member token "PatientServiceImpl" matches the constructor NAME (which IS the simple
        // type) → member EXACT; the leading token "PatientService" is a prefix of the type → type
        // PREFIX (a distinct leading token avoids the exact-name short-circuit and exercises the
        // banded ladder). This proves the member operand is the name, not the id "<init>" segment.
        List<RankedResult> results = search.search("PatientService PatientServiceImpl", "java.constructor",
                null, DEFAULT_CONTROLS);

        assertThat(results.get(0).artifactId()).isEqualTo(ctor);
        assertThat(results.get(0).explanation()).contains("type PREFIX").contains("member EXACT");
    }

    // ===== T019: minScore boundary =====

    @Test
    void splitOnlySurvivesDefaultMinScoreButIsFilteredByHigherMinScore() {
        String other = "java.method:com.example.OtherService#savePatient(Patient)";
        String impl = "java.method:com.example.PatientServiceImpl#savePatient(Patient)";
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                methodApp(other, "com.example.OtherService#savePatient(Patient)"),
                methodApp(impl, "com.example.PatientServiceImpl#savePatient(Patient)")), "generation-119");

        // default minScore 0.25 → split-only (0.58) survives.
        RetrievalControls atDefault = new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true,
                Set.of(), Set.of());
        assertThat(ids(search.search("PatientServiceImpl savePatient", "java.method", null, atDefault)))
                .contains(other);

        // minScore above the split-only band (0.6) → split-only filtered, impl (0.98) kept.
        RetrievalControls high = new RetrievalControls(0.6, 20, 32768, 8, 8, 200, true,
                Set.of(), Set.of());
        List<RankedResult> filtered = search.search("PatientServiceImpl savePatient", "java.method",
                null, high);
        assertThat(ids(filtered)).contains(impl).doesNotContain(other);
    }

    // ===== T016 / FR-009 / D9: test-scope deranking composes and may cross bands =====

    @Test
    void testScopeDerankingCanDropAHigherBandBelowAProductionLowerBand() {
        // A TEST-scoped type-EXACT candidate (0.98) is deranked ×0.7 → 0.686, which is BELOW a
        // PRODUCTION type-CONTAINS candidate (0.78, undecanked). So the production lower-band
        // candidate ranks first — the intended "production preferred" composition (bands are
        // non-overlapping only pre-deranking). Deterministic and exactly asserted.
        String testImpl = "java.method:com.example.PatientServiceImpl#savePatient(Patient)";
        String prodAbstract = "java.method:com.example.AbstractPatientServiceImpl#savePatient(Patient)";
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact(testImpl, "java.method", "app", "savePatient",
                        "com.example.PatientServiceImpl#savePatient(Patient)", "savePatient patient",
                        "module/src/test/java/com/example/PatientServiceImplTest.java"),
                artifact(prodAbstract, "java.method", "app", "savePatient",
                        "com.example.AbstractPatientServiceImpl#savePatient(Patient)", "savePatient patient",
                        "module/src/main/java/com/example/AbstractPatientServiceImpl.java")), "generation-119");

        List<RankedResult> results = search.search("PatientServiceImpl savePatient", "java.method",
                null, DEFAULT_CONTROLS);

        assertThat(ids(results)).containsExactly(prodAbstract, testImpl);
        assertThat(byId(results, prodAbstract).score()).isCloseTo(0.78, within(1e-6));   // CONTAINS, prod
        assertThat(byId(results, testImpl).score()).isCloseTo(0.98 * 0.7, within(1e-6)); // EXACT, deranked
    }

    // ===== T020: determinism / insertion-order independence =====

    @Test
    void rankingIsIdenticalAcrossRandomizedInsertionOrders() {
        List<String> baseline = null;
        for (long seed : List.of(1L, 7L, 42L, 999L)) {
            List<Artifact> shuffled = fourMethods();
            Collections.shuffle(shuffled, new java.util.Random(seed));
            LuceneArtifactSearch search = new LuceneArtifactSearch();
            search.index(shuffled, "generation-119");
            List<String> order = ids(search.search("PatientServiceImpl savePatient", "java.method",
                    null, DEFAULT_CONTROLS));
            if (baseline == null) {
                baseline = order;
                assertThat(order).first().isEqualTo(IMPL);
            } else {
                assertThat(order).as("seed=%s", seed).isEqualTo(baseline);
            }
        }
    }

    private static Artifact methodApp(String id, String qualifiedName) {
        return artifact(id, "java.method", "app", "savePatient", qualifiedName, "savePatient patient",
                "src/main/java/com/example/Example.java");
    }
}
