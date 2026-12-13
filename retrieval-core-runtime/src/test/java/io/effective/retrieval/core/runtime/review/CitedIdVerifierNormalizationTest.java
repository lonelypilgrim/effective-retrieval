package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.review.AdvisoryComment;
import io.effective.retrieval.core.api.model.review.AdvisoryZone;
import io.effective.retrieval.core.api.model.review.ClaimCheck;
import io.effective.retrieval.core.api.model.review.GroundingStatus;
import io.effective.retrieval.core.api.model.review.TargetReview;
import io.effective.retrieval.core.api.model.review.VerifierReport;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Feature 227: integration tests over {@link CitedIdVerifier#verify} with the citation-form normalizer
 * engaged. EXACT assertions on {@link GroundingStatus}, the EXACT recorded (ordered) cited-id set after
 * normalization, the EXACT unresolved-id list, and EXACT {@link VerifierReport} counts. Covers AC1-AC7,
 * the byte-parity preservation of canonical + 223-fact citations (AC5), determinism + reorder (AC6/D9),
 * the order-preserving mixed comment (AC7/D5), the reject policy (D6), and the single-build count (D8/V-9).
 */
class CitedIdVerifierNormalizationTest {

    private final CitedIdVerifier verifier = new CitedIdVerifier();

    // ---- canonical method ids ----
    private static final String CONCEPT_FQCN = "org.openmrs.api.impl.ConceptServiceImpl";
    private static final String GET_CONCEPT_INT =
            "java.method:" + CONCEPT_FQCN + "#getConcept(java.lang.Integer)";
    private static final String GET_CONCEPT_STR =
            "java.method:" + CONCEPT_FQCN + "#getConcept(java.lang.String)";
    private static final String BAR_SAVE = "java.method:com.acme.BarService#save()";
    private static final String FIELD_COUNT = "java.field:com.acme.Owner#count";

    // ---- fixture helpers -------------------------------------------------------

    private static Artifact method(String canonicalId, String simpleName) {
        return ReviewFixtures.artifact(canonicalId, "java.method", simpleName, "Src.java", 10,
                Confidence.EXACT);
    }

    private static Artifact field(String canonicalId, String simpleName) {
        return ReviewFixtures.artifact(canonicalId, "java.field", simpleName, "Src.java", 10, Confidence.EXACT);
    }

    private static GraphSnapshot snapshotOf(Artifact... artifacts) {
        return new io.effective.retrieval.graph.snapshot.GraphSnapshotStore()
                .build(ReviewFixtures.GEN, ReviewFixtures.GEN, List.of(artifacts), List.of());
    }

    private static PacketFactIndex factIndexWithModules(String... modules) {
        java.util.List<TargetReview> reviews = new java.util.ArrayList<>();
        for (String m : modules) {
            io.effective.retrieval.core.api.model.review.ArchitectureSection arch =
                    new io.effective.retrieval.core.api.model.review.ArchitectureSection(
                            m, null, false, List.of(), false, null, "");
            reviews.add(new TargetReview(ReviewFixtures.CLASS_IN_A, null, null, null, null, null, arch));
        }
        return PacketFactIndex.of(reviews, List.<ClaimCheck>of());
    }

    private static final PacketFactIndex NO_FACTS = PacketFactIndex.of(List.of(), List.of());

    private static AdvisoryZone raw(AdvisoryComment... comments) {
        return new AdvisoryZone(AdvisoryZone.PROVENANCE, "model=stub", List.of(comments), null,
                AdvisoryZone.DISCLAIMER, false, 0);
    }

    private static AdvisoryComment comment(String... citedIds) {
        return new AdvisoryComment("correctness", "info", "msg", List.of(citedIds));
    }

    // ===========================================================================
    // V-1 (AC1) — bare-module citation flips to VERIFIED; recorded id = module:<token>.
    // ===========================================================================
    @Test
    void bareModuleCitationBecomesVerifiedWithCanonicalModuleIdRecorded() { // V-1, AC1
        AdvisoryZone out = verifier.verify(raw(comment("api")),
                snapshotOf(), factIndexWithModules("api"), VerifierReport.POLICY_ANNOTATE);

        AdvisoryComment c = out.comments().get(0);
        assertThat(c.grounding()).isEqualTo(GroundingStatus.VERIFIED);
        assertThat(c.citedIds()).containsExactly("module:api");
        assertThat(c.unresolvedIds()).isEmpty();
        assertThat(out.verifierReport().fullyGrounded()).isEqualTo(1);
    }

    // ===========================================================================
    // V-2 (AC2) — unique simple-owner param-less method → VERIFIED; canonical recorded.
    // ===========================================================================
    @Test
    void uniqueParamlessMethodCitationBecomesVerifiedWithCanonicalIdRecorded() { // V-2, AC2
        AdvisoryZone out = verifier.verify(raw(comment("ConceptServiceImpl#getConcept")),
                snapshotOf(method(GET_CONCEPT_INT, "getConcept")), NO_FACTS, VerifierReport.POLICY_ANNOTATE);

        AdvisoryComment c = out.comments().get(0);
        assertThat(c.grounding()).isEqualTo(GroundingStatus.VERIFIED);
        assertThat(c.citedIds()).containsExactly(GET_CONCEPT_INT);
        assertThat(c.unresolvedIds()).isEmpty();
    }

    // ===========================================================================
    // V-3 (AC3) — ambiguous method citation stays UNRESOLVED; raw form retained.
    // ===========================================================================
    @Test
    void ambiguousMethodCitationStaysUnresolvedWithRawFormRetained() { // V-3, AC3
        AdvisoryZone out = verifier.verify(raw(comment(CONCEPT_FQCN + "#getConcept")),
                snapshotOf(method(GET_CONCEPT_INT, "getConcept"), method(GET_CONCEPT_STR, "getConcept")),
                NO_FACTS, VerifierReport.POLICY_ANNOTATE);

        AdvisoryComment c = out.comments().get(0);
        assertThat(c.grounding()).isEqualTo(GroundingStatus.UNRESOLVED);
        assertThat(c.citedIds()).containsExactly(CONCEPT_FQCN + "#getConcept");
        assertThat(c.unresolvedIds()).containsExactly(CONCEPT_FQCN + "#getConcept");
        assertThat(out.verifierReport().fullyGrounded()).isZero();
    }

    // ===========================================================================
    // V-3a (D1) — owner-less #save stays UNRESOLVED (single BarService#save present).
    // ===========================================================================
    @Test
    void ownerlessHashMethodStaysUnresolved() { // V-3a, SC-003a
        AdvisoryZone out = verifier.verify(raw(comment("#save")),
                snapshotOf(method(BAR_SAVE, "save")), NO_FACTS, VerifierReport.POLICY_ANNOTATE);

        AdvisoryComment c = out.comments().get(0);
        assertThat(c.grounding()).isEqualTo(GroundingStatus.UNRESOLVED);
        assertThat(c.unresolvedIds()).containsExactly("#save");
    }

    // ===========================================================================
    // V-4 (AC4) — fabricated citation stays UNRESOLVED, raw token retained.
    // ===========================================================================
    @Test
    void fabricatedCitationStaysUnresolved() { // V-4, AC4
        AdvisoryZone out = verifier.verify(raw(comment("org.fake.NoSuchClass#ghostMethod")),
                snapshotOf(method(GET_CONCEPT_INT, "getConcept")), NO_FACTS, VerifierReport.POLICY_ANNOTATE);

        AdvisoryComment c = out.comments().get(0);
        assertThat(c.grounding()).isEqualTo(GroundingStatus.UNRESOLVED);
        assertThat(c.unresolvedIds()).containsExactly("org.fake.NoSuchClass#ghostMethod");
    }

    // ===========================================================================
    // V-4f (D7) — #-token whose real artifact is a field stays UNRESOLVED.
    // ===========================================================================
    @Test
    void hashTokenCollidingWithFieldStaysUnresolved() { // V-4f, D7 (field)
        AdvisoryZone out = verifier.verify(raw(comment("Owner#count")),
                snapshotOf(field(FIELD_COUNT, "count")), NO_FACTS, VerifierReport.POLICY_ANNOTATE);

        AdvisoryComment c = out.comments().get(0);
        assertThat(c.grounding()).isEqualTo(GroundingStatus.UNRESOLVED);
        assertThat(c.unresolvedIds()).containsExactly("Owner#count");
    }

    @Test
    void hashTokenCollidingWithConstructorStaysUnresolved() { // V-4f, D7 (constructor)
        Artifact ctor = ReviewFixtures.artifact(
                "java.constructor:com.acme.Owner#<init>(java.lang.String)", "java.constructor", "<init>",
                "Src.java", 10, Confidence.EXACT);
        AdvisoryZone out = verifier.verify(raw(comment("Owner#<init>")),
                snapshotOf(ctor), NO_FACTS, VerifierReport.POLICY_ANNOTATE);

        AdvisoryComment c = out.comments().get(0);
        assertThat(c.grounding()).isEqualTo(GroundingStatus.UNRESOLVED);
        assertThat(c.unresolvedIds()).containsExactly("Owner#<init>");
    }

    // ===========================================================================
    // V-5 (AC5) — canonical + 223-fact citations byte-for-byte unchanged.
    // ===========================================================================
    @Test
    void canonicalIdCitationIsByteForByteUnchanged() { // V-5(i), AC5
        GraphSnapshot snapshot = snapshotOf(method(GET_CONCEPT_INT, "getConcept"));
        AdvisoryZone out = verifier.verify(raw(comment(GET_CONCEPT_INT)),
                snapshot, NO_FACTS, VerifierReport.POLICY_ANNOTATE);

        AdvisoryComment c = out.comments().get(0);
        assertThat(c.grounding()).isEqualTo(GroundingStatus.VERIFIED);
        assertThat(c.citedIds()).containsExactly(GET_CONCEPT_INT); // recorded verbatim, NOT re-canonicalized
        assertThat(c.unresolvedIds()).isEmpty();
        VerifierReport r = out.verifierReport();
        assertThat(r.totalComments()).isEqualTo(1);
        assertThat(r.fullyGrounded()).isEqualTo(1);
        assertThat(r.withUnresolvedIds()).isZero();
        assertThat(r.rejected()).isZero();
    }

    @Test
    void packetFactCitationIsByteForByteUnchanged() { // V-5(ii), AC5
        PacketFactIndex index = factIndexWithModules("api");
        AdvisoryZone out = verifier.verify(raw(
                comment("module:api"),                 // bare 223-fact form (already resolves via fact path)
                comment("architecture:module:api")),   // prefixed 223-fact form
                snapshotOf(), index, VerifierReport.POLICY_ANNOTATE);

        // The recorded id is the RAW citation (normalizer NOT consulted — the fact check already passed).
        assertThat(out.comments().get(0).grounding()).isEqualTo(GroundingStatus.VERIFIED);
        assertThat(out.comments().get(0).citedIds()).containsExactly("module:api");
        assertThat(out.comments().get(1).grounding()).isEqualTo(GroundingStatus.VERIFIED);
        assertThat(out.comments().get(1).citedIds()).containsExactly("architecture:module:api");
    }

    // ===========================================================================
    // V-6 (AC6) — determinism across runs + reorder determinism (D9).
    // ===========================================================================
    @Test
    void verifyIsDeterministicAcrossRuns() { // V-6(i), AC6
        GraphSnapshot snapshot = snapshotOf(method(GET_CONCEPT_INT, "getConcept"));
        AdvisoryZone zone = raw(
                comment("ConceptServiceImpl#getConcept"),
                comment("org.fake.NoSuchClass#ghostMethod"));
        AdvisoryZone first = verifier.verify(zone, snapshot, NO_FACTS, VerifierReport.POLICY_ANNOTATE);
        AdvisoryZone second = verifier.verify(zone, snapshot, NO_FACTS, VerifierReport.POLICY_ANNOTATE);

        assertThat(second.comments()).isEqualTo(first.comments());
        assertThat(first.comments().get(0).citedIds()).containsExactly(GET_CONCEPT_INT);
    }

    @Test
    void verifyIsIndependentOfArtifactsInsertionOrder() { // V-6(ii), D9
        Artifact a = method(GET_CONCEPT_INT, "getConcept");
        Artifact b = method(BAR_SAVE, "save");
        AdvisoryZone zone = raw(comment("ConceptServiceImpl#getConcept"));

        AdvisoryZone forward = verifier.verify(zone, snapshotOf(a, b), NO_FACTS,
                VerifierReport.POLICY_ANNOTATE);
        AdvisoryZone reversed = verifier.verify(zone, snapshotOf(b, a), NO_FACTS,
                VerifierReport.POLICY_ANNOTATE);

        assertThat(forward.comments().get(0).citedIds()).containsExactly(GET_CONCEPT_INT);
        assertThat(reversed.comments()).isEqualTo(forward.comments());
    }

    // ===========================================================================
    // V-7 (AC7, D5) — mixed comment: order-preserving canonical substitution.
    // ===========================================================================
    @Test
    void mixedCommentExactOrderedRecordedList() { // V-7, AC7, D5 (precise)
        String canonicalA = GET_CONCEPT_STR; // a real, already-canonical id (resolves via snapshot.exists)
        // methodB resolves from the param-less form; distinct method name keeps it unique (not ambiguous
        // with canonicalA's getConcept).
        String methodB = "java.method:" + CONCEPT_FQCN + "#refreshConcept(java.lang.Integer)";
        GraphSnapshot snapshot = snapshotOf(method(canonicalA, "getConcept"), method(methodB, "refreshConcept"));

        AdvisoryZone out = verifier.verify(raw(
                comment(canonicalA, "ConceptServiceImpl#refreshConcept", "fabricatedC")),
                snapshot, NO_FACTS, VerifierReport.POLICY_ANNOTATE);

        AdvisoryComment c = out.comments().get(0);
        assertThat(c.grounding()).isEqualTo(GroundingStatus.PARTIAL);
        assertThat(c.citedIds()).containsExactly(canonicalA, methodB, "fabricatedC");
        assertThat(c.unresolvedIds()).containsExactly("fabricatedC");
    }

    @Test
    void allResolvableMixedFormsAreVerifiedAndAllFabricatedAreUnresolved() { // V-7 supporting
        GraphSnapshot snapshot = snapshotOf(method(GET_CONCEPT_INT, "getConcept"));
        AdvisoryZone out = verifier.verify(raw(
                comment(GET_CONCEPT_INT, "ConceptServiceImpl#getConcept"), // both resolve -> VERIFIED
                comment("ghost:one", "ghost:two")),                        // none resolve -> UNRESOLVED
                snapshot, NO_FACTS, VerifierReport.POLICY_ANNOTATE);

        assertThat(out.comments().get(0).grounding()).isEqualTo(GroundingStatus.VERIFIED);
        // both cited ids collapse to the same canonical id; deduped in the LinkedHashSet -> single entry.
        assertThat(out.comments().get(0).citedIds()).containsExactly(GET_CONCEPT_INT);
        assertThat(out.comments().get(1).grounding()).isEqualTo(GroundingStatus.UNRESOLVED);
    }

    // ===========================================================================
    // V-8 (D6) — exact VerifierReport arithmetic over a mixed 3-comment zone.
    // ===========================================================================
    @Test
    void verifierReportArithmeticOverMixedZone() { // V-8, D6
        GraphSnapshot snapshot = snapshotOf(method(GET_CONCEPT_INT, "getConcept"));
        AdvisoryZone out = verifier.verify(raw(
                comment("ConceptServiceImpl#getConcept"),                 // VERIFIED (normalized)
                comment(GET_CONCEPT_INT, "fabricatedX"),                  // PARTIAL
                comment("fabricatedY")),                                  // UNRESOLVED
                snapshot, NO_FACTS, VerifierReport.POLICY_ANNOTATE);

        assertThat(out.comments()).extracting(AdvisoryComment::grounding).containsExactly(
                GroundingStatus.VERIFIED, GroundingStatus.PARTIAL, GroundingStatus.UNRESOLVED);
        VerifierReport r = out.verifierReport();
        assertThat(r.totalComments()).isEqualTo(3);
        assertThat(r.fullyGrounded()).isEqualTo(1);
        assertThat(r.withUnresolvedIds()).isEqualTo(2);
        assertThat(r.rejected()).isZero();
    }

    // ===========================================================================
    // T022 (D6) — reject policy drops fabricated comment; buckets otherwise unchanged.
    // ===========================================================================
    @Test
    void rejectPolicyDropsFabricatedCommentAndCountsRejectedExactly() { // T022, D6
        GraphSnapshot snapshot = snapshotOf(method(GET_CONCEPT_INT, "getConcept"));
        AdvisoryZone out = verifier.verify(raw(
                comment("ConceptServiceImpl#getConcept"), // normalized -> VERIFIED -> kept
                comment("fabricatedZ")),                  // UNRESOLVED -> dropped under reject
                snapshot, NO_FACTS, VerifierReport.POLICY_REJECT);

        assertThat(out.comments()).hasSize(1);
        assertThat(out.comments().get(0).grounding()).isEqualTo(GroundingStatus.VERIFIED);
        assertThat(out.comments().get(0).citedIds()).containsExactly(GET_CONCEPT_INT);
        VerifierReport r = out.verifierReport();
        assertThat(r.totalComments()).isEqualTo(2);
        assertThat(r.fullyGrounded()).isEqualTo(1);
        assertThat(r.withUnresolvedIds()).isEqualTo(1);
        assertThat(r.rejected()).isEqualTo(1);
        assertThat(r.policy()).isEqualTo(VerifierReport.POLICY_REJECT);
    }

    // ===========================================================================
    // V-9 (D8) — snapshot.artifacts() invoked EXACTLY ONCE per verify.
    // ===========================================================================
    @Test
    void artifactsInvokedExactlyOncePerVerifyRegardlessOfCommentCount() { // V-9, D8
        CountingSnapshot snapshot =
                new CountingSnapshot(snapshotOf(method(GET_CONCEPT_INT, "getConcept")));
        AdvisoryZone zone = raw(
                comment("ConceptServiceImpl#getConcept", "fabricated:a", "fabricated:b"),
                comment("org.fake.NoSuchClass#x", "org.fake.NoSuchClass#y"),
                comment("more:fabrication"));

        verifier.verify(zone, snapshot, NO_FACTS, VerifierReport.POLICY_ANNOTATE);

        assertThat(snapshot.artifactsCalls.get()).isEqualTo(1);
    }

    /** A delegating snapshot that counts {@code artifacts()} invocations (D8/V-9). */
    private static final class CountingSnapshot implements GraphSnapshot {
        private final GraphSnapshot delegate;
        final AtomicInteger artifactsCalls = new AtomicInteger();

        CountingSnapshot(GraphSnapshot delegate) {
            this.delegate = delegate;
        }

        @Override
        public Iterable<Artifact> artifacts() {
            artifactsCalls.incrementAndGet();
            return delegate.artifacts();
        }

        @Override
        public String schemaVersion() {
            return delegate.schemaVersion();
        }

        @Override
        public String artifactGenerationId() {
            return delegate.artifactGenerationId();
        }

        @Override
        public String graphGenerationId() {
            return delegate.graphGenerationId();
        }

        @Override
        public long artifactCount() {
            return delegate.artifactCount();
        }

        @Override
        public long linkCount() {
            return delegate.linkCount();
        }

        @Override
        public Optional<Artifact> artifact(String id) {
            return delegate.artifact(id);
        }

        @Override
        public boolean exists(String id) {
            return delegate.exists(id);
        }

        @Override
        public Iterable<String> neighborsOut(String id) {
            return delegate.neighborsOut(id);
        }

        @Override
        public Iterable<String> neighborsIn(String id) {
            return delegate.neighborsIn(id);
        }

        @Override
        public Iterable<Link> linksFrom(String id) {
            return delegate.linksFrom(id);
        }

        @Override
        public Iterable<Link> linksTo(String id) {
            return delegate.linksTo(id);
        }

        @Override
        public Iterable<Link> linksUnboundedScan() {
            return delegate.linksUnboundedScan();
        }
    }
}
