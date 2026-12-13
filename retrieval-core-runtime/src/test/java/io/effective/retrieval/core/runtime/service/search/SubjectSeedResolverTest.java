package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.ResolvedSubject;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.SkipReason;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.SubjectSeedResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 299 (T008): the {@link SubjectSeedResolver} — shape gate, distinctiveness cap±1, truncated /
 * omitted candidate rejection, UNRESOLVED skip, and the TQ-008 aggregate-cap overflow oracle. A canned
 * {@link SubjectSeedResolver.SymbolResolver} maps a token surface to a fixed resolution outcome, so the
 * gate/cap logic is exercised in isolation of the Lucene index.
 */
class SubjectSeedResolverTest {

    // ─── shape gate (FR-004/D6) ──

    @Test
    void shapeGateAdmitsIdentifierShapedTokensRejectsProseAndSnakeCase() {
        assertThat(SubjectSeedResolver.shapeEligible("Concept")).isTrue();
        assertThat(SubjectSeedResolver.shapeEligible("HibernatePatientDAO")).isTrue();
        assertThat(SubjectSeedResolver.shapeEligible("org.x.Foo")).isTrue();
        assertThat(SubjectSeedResolver.shapeEligible("Type#m")).isTrue();

        assertThat(SubjectSeedResolver.shapeEligible("tests")).isFalse();
        assertThat(SubjectSeedResolver.shapeEligible("service")).isFalse();
        assertThat(SubjectSeedResolver.shapeEligible("patient_service")).isFalse();
    }

    @Test
    void onlyShapeGatedTokensAreResolvedProseTokensNeverHitTheResolver() {
        FakeResolver fake = new FakeResolver();
        fake.unique("Concept", "java.class:Concept", "java.class", Confidence.EXACT);
        SubjectSeedResolver resolver = new SubjectSeedResolver(fake);

        SubjectSeedResult result = resolver.resolve("HibernatePatientDAO tests");
        // "tests" is prose (lowercase) → never resolved, no skip. "HibernatePatientDAO" is shape-gated but
        // the fake has no mapping for it ⇒ NONE ⇒ UNRESOLVED skip. "tests" never appears in the audit.
        assertThat(fake.requestedNames).containsExactly("HibernatePatientDAO");
        assertThat(result.skips()).extracting(SubjectSeedResolver.SubjectSeedSkip::tokenSurface)
                .doesNotContain("tests");
    }

    // ─── distinctiveness cap±1 (FR-005) ──

    @Test
    void candidatesAtCapSeedAllCandidatesButOverCapIsNonDistinctive() {
        FakeResolver atCap = new FakeResolver();
        atCap.candidates("Service", 0,
                ref("java.interface:Service", Confidence.EXACT),
                ref("java.class:ServiceA", Confidence.INFERRED),
                ref("java.class:ServiceB", Confidence.INFERRED),
                ref("java.class:ServiceC", Confidence.INFERRED),
                ref("java.class:ServiceD", Confidence.INFERRED)); // exactly 5 = DISTINCTIVENESS_CAP
        SubjectSeedResult atCapResult = new SubjectSeedResolver(atCap).resolve("Service");
        assertThat(atCapResult.subjects()).hasSize(5);
        assertThat(atCapResult.skips()).isEmpty();

        FakeResolver overCap = new FakeResolver();
        List<ResolvedRef> six = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            six.add(ref("java.class:S" + i, Confidence.INFERRED));
        }
        overCap.candidatesList("Service", 0, six); // 6 > cap ⇒ non-distinctive
        SubjectSeedResult overCapResult = new SubjectSeedResolver(overCap).resolve("Service");
        assertThat(overCapResult.subjects()).isEmpty();
        assertThat(overCapResult.skips()).containsExactly(
                new SubjectSeedResolver.SubjectSeedSkip("Service", SkipReason.NON_DISTINCTIVE));
    }

    @Test
    void truncatedOrOmittedCandidateScanIsSkippedEvenAtOrUnderCap() {
        // I2 positive control: a same-SIZE candidate set that is NOT truncated seeds; only the truncated /
        // omitted variant is rejected — proving it is the truncation, not the size, that blocks seeding.
        FakeResolver truncated = new FakeResolver();
        truncated.candidates("Dao", 2, // omittedCount=2 ⇒ truncated ⇒ non-distinctive even though size<=5
                ref("java.class:DaoA", Confidence.EXACT),
                ref("java.class:DaoB", Confidence.INFERRED));
        SubjectSeedResult truncatedResult = new SubjectSeedResolver(truncated).resolve("Dao");
        assertThat(truncatedResult.subjects()).isEmpty();
        assertThat(truncatedResult.skips()).containsExactly(
                new SubjectSeedResolver.SubjectSeedSkip("Dao", SkipReason.NON_DISTINCTIVE));

        FakeResolver clean = new FakeResolver();
        clean.candidates("Dao", 0, // same size (2), omittedCount=0 ⇒ NOT truncated ⇒ seeds both
                ref("java.class:DaoA", Confidence.EXACT),
                ref("java.class:DaoB", Confidence.INFERRED));
        SubjectSeedResult cleanResult = new SubjectSeedResolver(clean).resolve("Dao");
        assertThat(cleanResult.subjects()).extracting(ResolvedSubject::artifactId)
                .containsExactly("java.class:DaoA", "java.class:DaoB");
        assertThat(cleanResult.skips()).isEmpty();
    }

    @Test
    void unresolvedTokenIsRecordedAsUnresolvedSkip() {
        FakeResolver fake = new FakeResolver(); // no mapping ⇒ NONE
        SubjectSeedResult result = new SubjectSeedResolver(fake).resolve("Ghost");
        assertThat(result.subjects()).isEmpty();
        assertThat(result.skips()).containsExactly(
                new SubjectSeedResolver.SubjectSeedSkip("Ghost", SkipReason.UNRESOLVED));
    }

    // ─── TQ-008: aggregate overflow retains exactly 5 in confidence-desc/artifactId-asc order ──

    @Test
    void aggregateOverflowRetainsExactlyCapInConfidenceThenIdOrderWithTruncatedSkips() {
        FakeResolver fake = new FakeResolver();
        // Token "Alpha" → 3 UNIQUE-equivalent via a CANDIDATES set; "Beta" → 3 more. 6 distinct subjects.
        fake.candidates("Alpha", 0,
                ref("java.class:A_exact", Confidence.EXACT),
                ref("java.class:A_inferred", Confidence.INFERRED),
                ref("java.class:A_heuristic", Confidence.HEURISTIC));
        fake.candidates("Beta", 0,
                ref("java.class:B_exact", Confidence.EXACT),
                ref("java.class:B_inferred", Confidence.INFERRED),
                ref("java.class:B_heuristic", Confidence.HEURISTIC));

        SubjectSeedResult result = new SubjectSeedResolver(fake).resolve("Alpha Beta");

        // Order: confidence weight desc, then artifactId asc. Two EXACT (A_exact < B_exact), two INFERRED
        // (A_inferred < B_inferred), then the FIRST HEURISTIC by id asc (A_heuristic). B_heuristic is
        // dropped (6th) ⇒ AGGREGATE_TRUNCATED under token "Beta".
        assertThat(result.subjects()).extracting(ResolvedSubject::artifactId)
                .containsExactly("java.class:A_exact", "java.class:B_exact",
                        "java.class:A_inferred", "java.class:B_inferred", "java.class:A_heuristic");
        assertThat(result.subjects()).hasSize(SubjectSeedResolver.AGGREGATE_SUBJECT_SEED_CAP);
        assertThat(result.skips()).containsExactly(
                new SubjectSeedResolver.SubjectSeedSkip("Beta", SkipReason.AGGREGATE_TRUNCATED));
    }

    // ─── multi-identifier query resolves more than one subject ──

    @Test
    void multipleDistinctIdentifierTokensEachSeedOneSubject() {
        FakeResolver fake = new FakeResolver();
        fake.unique("Concept", "java.class:Concept", "java.class", Confidence.EXACT);
        fake.unique("Patient", "java.class:Patient", "java.class", Confidence.EXACT);

        SubjectSeedResult result = new SubjectSeedResolver(fake).resolve("Concept and Patient");

        assertThat(result.subjects()).extracting(ResolvedSubject::artifactId)
                .containsExactly("java.class:Concept", "java.class:Patient");
        assertThat(result.skips()).isEmpty();
    }

    @Test
    void sameSubjectNamedByTwoTokensConsumesOneCapSlot() {
        FakeResolver fake = new FakeResolver();
        fake.unique("Concept", "java.class:Concept", "java.class", Confidence.EXACT);
        fake.unique("ConceptClass", "java.class:Concept", "java.class", Confidence.INFERRED);

        SubjectSeedResult result = new SubjectSeedResolver(fake).resolve("Concept ConceptClass");

        assertThat(result.subjects()).extracting(ResolvedSubject::artifactId)
                .containsExactly("java.class:Concept");
    }

    // ─── fixtures ──

    private static ResolvedRef ref(String artifactId, Confidence confidence) {
        String kind = artifactId.substring(0, artifactId.indexOf(':'));
        String name = artifactId.substring(artifactId.indexOf(':') + 1);
        return new ResolvedRef(artifactId, kind, name, name, confidence, List.of(), "src/" + name + ".java", 1);
    }

    /** A canned resolver: token surface → fixed {@link ResolveSymbolOutcome}. */
    private static final class FakeResolver implements SubjectSeedResolver.SymbolResolver {
        private final Map<String, ResolveSymbolOutcome> byName = new LinkedHashMap<>();
        private final List<String> requestedNames = new ArrayList<>();

        void unique(String name, String artifactId, String kind, Confidence confidence) {
            byName.put(name, ResolveSymbolOutcome.unique(
                    new ResolvedRef(artifactId, kind, name, name, confidence, List.of(), "src/x.java", 1),
                    "g1", GenerationFreshnessState.CURRENT, List.of()));
        }

        void candidates(String name, int omittedCount, ResolvedRef... refs) {
            candidatesList(name, omittedCount, List.of(refs));
        }

        void candidatesList(String name, int omittedCount, List<ResolvedRef> refs) {
            byName.put(name, ResolveSymbolOutcome.candidates(refs, omittedCount, "g1",
                    GenerationFreshnessState.CURRENT, List.of()));
        }

        @Override
        public ResolveSymbolOutcome resolve(ResolveSymbolRequest request) {
            requestedNames.add(request.name());
            ResolveSymbolOutcome outcome = byName.get(request.name());
            return outcome != null
                    ? outcome
                    : ResolveSymbolOutcome.none("g1", GenerationFreshnessState.CURRENT, List.of());
        }
    }
}
