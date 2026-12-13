package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.ClaimCheck;
import io.effective.retrieval.core.api.model.review.TargetReview;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Feature 227: pure-unit tests for {@link ArtifactCitationNormalizer}. EXACT assertions on the returned
 * {@code Optional<String>} (present canonical id vs. empty); covers each normalization FORM (C-1, C-2/C-2s,
 * C-4 param-stripping over REAL-format ids), the param-less uniqueness gate + every false-grounding negative
 * vector (C-3 owner-less, C-5 ambiguity over a param-carrying citation, C-6 fabrication, C-7f field / C-7c
 * constructor collision), totality (C-7), and reorder determinism (C-8 seed). The normalizer is consulted ONLY
 * on the would-be-UNRESOLVED branch, so these tests build the snapshot/factIndex directly and call
 * {@code normalize} with non-canonical forms.
 *
 * <p>All method fixtures use REAL-format canonical ids exactly as the indexer emits them
 * ({@code JavaDeclarationArtifactFactory}/{@code ArtifactIds#javaMethod}): FQCN-qualified params, generics
 * RETAINED, varargs rendered as {@code Type...} (NOT {@code []}). Since the normalizer resolves a method
 * citation by stripping the cited params and matching only {@code (owner, name)}, these fixtures prove
 * resolution against the ACTUAL id shape — not an invented erased form.
 */
class ArtifactCitationNormalizerTest {

    // ---- canonical method ids (REAL indexer format: java.method:<FQCN>#<name>(<params>)) ----
    private static final String CONCEPT_FQCN = "org.openmrs.api.impl.ConceptServiceImpl";
    private static final String GET_CONCEPT_INT =
            "java.method:" + CONCEPT_FQCN + "#getConcept(java.lang.Integer)";
    private static final String GET_CONCEPT_STR =
            "java.method:" + CONCEPT_FQCN + "#getConcept(java.lang.String)";
    private static final String BAR_SAVE = "java.method:com.acme.BarService#save()";
    // REAL indexer format: generics RETAINED, varargs as 'Type...' (NOT '[]').
    private static final String MAP_PUT =
            "java.method:com.acme.MyMap#put(java.lang.Object,java.lang.Object)";
    private static final String VARARGS_FORMAT =
            "java.method:com.acme.Fmt#format(java.lang.String...)";
    private static final String REPO_FIND_ALL =
            "java.method:com.acme.Repo#findAll(java.util.List<java.lang.String>)";

    // ---- fixture helpers -------------------------------------------------------

    /** Build a method artifact with a fully canonical {@code java.method:} id. */
    private static Artifact method(String canonicalId, String simpleName) {
        return ReviewFixtures.artifact(canonicalId, "java.method", simpleName, "Src.java", 10,
                Confidence.EXACT);
    }

    private static Artifact field(String canonicalId, String simpleName) {
        return ReviewFixtures.artifact(canonicalId, "java.field", simpleName, "Src.java", 10, Confidence.EXACT);
    }

    private static Artifact constructor(String canonicalId, String simpleName) {
        return ReviewFixtures.artifact(canonicalId, "java.constructor", simpleName, "Src.java", 10,
                Confidence.EXACT);
    }

    private static GraphSnapshot snapshotOf(Artifact... artifacts) {
        return new io.effective.retrieval.graph.snapshot.GraphSnapshotStore()
                .build(ReviewFixtures.GEN, ReviewFixtures.GEN, List.of(artifacts), List.of());
    }

    /** A fact index carrying the given {@code module:<name>} facts (via an architecture section per module). */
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

    // ===========================================================================
    // C-1 (US1) — bare module token whose module:<token> fact exists → present.
    // ===========================================================================
    @Test
    void bareModuleTokenWithExistingFactResolvesToModuleKey() { // C-1, AC1
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(), factIndexWithModules("api"));

        Optional<String> result = n.normalize("api");

        assertThat(result).contains("module:api");
    }

    // ===========================================================================
    // C-2 / C-2s (US1) — unique param-less Owner#method, FQCN owner AND simple owner.
    // ===========================================================================
    @Test
    void fqcnOwnerParamlessUniqueMethodResolvesToCanonicalId() { // C-2, AC2
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(method(GET_CONCEPT_INT, "getConcept")), NO_FACTS);

        Optional<String> result = n.normalize(CONCEPT_FQCN + "#getConcept");

        assertThat(result).contains(GET_CONCEPT_INT);
    }

    @Test
    void simpleOwnerParamlessUniqueMethodResolvesToCanonicalId() { // C-2s, AC2 (dogfood)
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(method(GET_CONCEPT_INT, "getConcept")), NO_FACTS);

        Optional<String> result = n.normalize("ConceptServiceImpl#getConcept");

        assertThat(result).contains(GET_CONCEPT_INT);
    }

    // ===========================================================================
    // C-4 (US1) — a param-CARRYING citation strips its params and resolves via the
    // (owner, name) uniqueness gate against the REAL-format canonical id (generics
    // retained, varargs as 'Type...'). The cited param spelling is irrelevant.
    // ===========================================================================
    @Test
    void paramCarryingCitationStripsParamsAndResolvesToSoleRealFormatOverload() { // C-4 (sole overload)
        // Canonical id keeps FQCN-qualified params; cited form spells them differently — both ignored.
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(method(MAP_PUT, "put")), NO_FACTS);

        Optional<String> result = n.normalize("MyMap#put(Object,Object)");

        assertThat(result).contains(MAP_PUT); // recorded id = the sole overload's full real-format id
    }

    @Test
    void varargsRealFormatIdResolvesRegardlessOfCitedParamSpelling() { // C-4 (varargs canonical = 'Type...')
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(method(VARARGS_FORMAT, "format")), NO_FACTS);

        // Cited as '[]', canonical is 'java.lang.String...' — params stripped, resolves on (owner, name).
        Optional<String> result = n.normalize("Fmt#format(String[])");

        assertThat(result).contains(VARARGS_FORMAT);
    }

    @Test
    void genericsRetainedRealFormatIdResolvesFromParamCarryingCitation() { // C-4 (generics RETAINED in canonical)
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(method(REPO_FIND_ALL, "findAll")), NO_FACTS);

        // Canonical RETAINS '<java.lang.String>'; cited form differs — params ignored, resolves on (owner, name).
        Optional<String> result = n.normalize("Repo#findAll(List)");

        assertThat(result).contains(REPO_FIND_ALL);
    }

    @Test
    void emptyParamListResolvesUniqueNoArgMethod() { // C-4 (m() — params stripped to nothing)
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(method(BAR_SAVE, "save")), NO_FACTS);

        Optional<String> result = n.normalize("BarService#save()");

        assertThat(result).contains(BAR_SAVE);
    }

    // ===========================================================================
    // C-8 seed (US1) — reorder determinism micro-case (full V-6 in TEST-VERIFIER).
    // ===========================================================================
    @Test
    void reorderedArtifactsYieldIdenticalResolution() { // C-8 (D9)
        Artifact a = method(GET_CONCEPT_INT, "getConcept");
        Artifact b = method(BAR_SAVE, "save");
        ArtifactCitationNormalizer forward =
                ArtifactCitationNormalizer.of(snapshotOf(a, b), NO_FACTS);
        ArtifactCitationNormalizer reversed =
                ArtifactCitationNormalizer.of(snapshotOf(b, a), NO_FACTS);

        Optional<String> r1 = forward.normalize("ConceptServiceImpl#getConcept");
        Optional<String> r2 = reversed.normalize("ConceptServiceImpl#getConcept");

        assertThat(r1).contains(GET_CONCEPT_INT);
        assertThat(r2).isEqualTo(r1);
    }

    @Test
    void reorderedArtifactsYieldIdenticalResolutionForParamCarryingCitation() { // C-8 / I2 (param-carrying)
        // A params-carrying citation resolving via the sole-overload path must record the identical canonical id
        // regardless of snapshot.artifacts() iteration order (closes critique I2).
        Artifact a = method(GET_CONCEPT_INT, "getConcept");
        Artifact b = method(BAR_SAVE, "save");
        ArtifactCitationNormalizer forward = ArtifactCitationNormalizer.of(snapshotOf(a, b), NO_FACTS);
        ArtifactCitationNormalizer reversed = ArtifactCitationNormalizer.of(snapshotOf(b, a), NO_FACTS);

        Optional<String> r1 = forward.normalize("ConceptServiceImpl#getConcept(java.lang.String)");
        Optional<String> r2 = reversed.normalize("ConceptServiceImpl#getConcept(java.lang.String)");

        assertThat(r1).contains(GET_CONCEPT_INT);
        assertThat(r2).isEqualTo(r1);
    }

    // ===========================================================================
    // C-3 (US2, D1) — owner-less #method NEVER resolves (single BarService#save).
    // ===========================================================================
    @Test
    void ownerlessHashMethodDoesNotResolveEvenWhenGloballyUnique() { // C-3, SC-003a
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(method(BAR_SAVE, "save")), NO_FACTS);

        assertThat(n.normalize("#save")).isEmpty();
    }

    // ===========================================================================
    // C-5 (US2, AC3) — ambiguity: overloads (FQCN) AND duplicated simple owner.
    // ===========================================================================
    @Test
    void fqcnOwnerWithTwoOverloadsIsAmbiguousAndDoesNotResolve() { // C-5 (overloads, size>=2)
        ArtifactCitationNormalizer n = ArtifactCitationNormalizer.of(
                snapshotOf(method(GET_CONCEPT_INT, "getConcept"), method(GET_CONCEPT_STR, "getConcept")),
                NO_FACTS);

        assertThat(n.normalize(CONCEPT_FQCN + "#getConcept")).isEmpty();
    }

    @Test
    void simpleOwnerNameDuplicatedAcrossPackagesIsAmbiguous() { // C-5 (D2 simple-owner ambiguity)
        String pkg1 = "java.method:com.one.Owner#process(java.lang.Integer)";
        String pkg2 = "java.method:com.two.Owner#process(java.lang.String)";
        ArtifactCitationNormalizer n = ArtifactCitationNormalizer.of(
                snapshotOf(method(pkg1, "process"), method(pkg2, "process")), NO_FACTS);

        assertThat(n.normalize("Owner#process")).isEmpty();
    }

    @Test
    void paramCarryingCitationWithTwoFqcnOverloadsIsAmbiguous() { // C-5 / I1 (params stripped, ≥2 overloads)
        // FQCN owner with two real-format overloads: stripping the cited params leaves (owner, name) matching
        // BOTH → MUST stay empty. There is no wrong-overload grounding (closes critique I1).
        ArtifactCitationNormalizer n = ArtifactCitationNormalizer.of(
                snapshotOf(method(GET_CONCEPT_INT, "getConcept"), method(GET_CONCEPT_STR, "getConcept")),
                NO_FACTS);

        assertThat(n.normalize(CONCEPT_FQCN + "#getConcept(java.lang.Integer)")).isEmpty();
    }

    @Test
    void paramCarryingCitationWithTwoSimpleOwnerOverloadsIsAmbiguous() { // C-5 (simple-owner, params stripped)
        // Two classes share the simple owner-name 'Owner'; stripping cited params leaves (Owner, put) matching
        // both → MUST stay empty (never pick a winner).
        String pkg1 = "java.method:com.one.Owner#put(java.lang.Object)";
        String pkg2 = "java.method:com.two.Owner#put(java.lang.String)";
        ArtifactCitationNormalizer n = ArtifactCitationNormalizer.of(
                snapshotOf(method(pkg1, "put"), method(pkg2, "put")), NO_FACTS);

        assertThat(n.normalize("Owner#put(java.lang.Object)")).isEmpty();
    }

    @Test
    void paramCarryingCitationWithSoleFqcnOverloadResolvesToThatId() { // C-5 / I1 (sole overload → VERIFIED)
        // Exactly one overload under (FQCN, name): the param-carrying citation resolves to that sole real-format
        // id regardless of the cited params (existence is true; closes critique I1's resolve-side).
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(method(GET_CONCEPT_INT, "getConcept")), NO_FACTS);

        assertThat(n.normalize(CONCEPT_FQCN + "#getConcept(java.lang.String)")).contains(GET_CONCEPT_INT);
    }

    // ===========================================================================
    // C-7f / C-7c (US2, D7) — field/constructor collisions never match a method.
    // ===========================================================================
    @Test
    void hashTokenWhoseRealArtifactIsFieldDoesNotResolve() { // C-7f (D7)
        ArtifactCitationNormalizer n = ArtifactCitationNormalizer.of(
                snapshotOf(field("java.field:com.acme.Owner#count", "count")), NO_FACTS);

        assertThat(n.normalize("Owner#count")).isEmpty();
    }

    @Test
    void hashTokenWhoseRealArtifactIsConstructorDoesNotResolve() { // C-7c (D7)
        ArtifactCitationNormalizer n = ArtifactCitationNormalizer.of(
                snapshotOf(constructor("java.constructor:com.acme.Owner#<init>(java.lang.String)", "<init>")),
                NO_FACTS);

        assertThat(n.normalize("Owner#<init>")).isEmpty();
    }

    // ===========================================================================
    // C-6 (US2, AC4) — fabrication: no fact, no artifact → empty (method + module).
    // ===========================================================================
    @Test
    void fabricatedMethodTokenDoesNotResolve() { // C-6, AC4
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(method(GET_CONCEPT_INT, "getConcept")), NO_FACTS);

        assertThat(n.normalize("org.fake.NoSuchClass#ghostMethod")).isEmpty();
    }

    @Test
    void bareFabricatedModuleTokenWithNoFactDoesNotResolve() { // C-6 (bare-module fact absent)
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(), factIndexWithModules("api"));

        assertThat(n.normalize("notamodule")).isEmpty();
    }

    // ===========================================================================
    // C-7 (US3) — totality: null / blank / prefix-only → empty, no throw.
    // ===========================================================================
    @Test
    void nullCitedIdReturnsEmptyWithoutThrowing() { // C-7
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(method(GET_CONCEPT_INT, "getConcept")), NO_FACTS);

        assertThat(n.normalize(null)).isEmpty();
    }

    @Test
    void blankCitedIdReturnsEmptyWithoutThrowing() { // C-7
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(method(GET_CONCEPT_INT, "getConcept")), NO_FACTS);

        assertThat(n.normalize("   ")).isEmpty();
    }

    @Test
    void prefixOnlyTokenThatIsNeitherMethodNorModuleReturnsEmpty() { // C-7
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(method(GET_CONCEPT_INT, "getConcept")), NO_FACTS);

        // "java.method:" contains ':' so it is NOT a bare-module token, and has no owner#name shape.
        assertThat(n.normalize("java.method:")).isEmpty();
    }

    @Test
    void nullSnapshotProducesEmptyIndexAndResolvesNothing() { // null-safe construction
        ArtifactCitationNormalizer n = ArtifactCitationNormalizer.of(null, NO_FACTS);

        assertThat(n.normalize("ConceptServiceImpl#getConcept")).isEmpty();
    }

    @Test
    void methodNamePresentButOwnerMismatchDoesNotResolve() { // edge: owner always part of the key
        ArtifactCitationNormalizer n =
                ArtifactCitationNormalizer.of(snapshotOf(method(GET_CONCEPT_INT, "getConcept")), NO_FACTS);

        // method 'getConcept' exists, but never under owner 'WrongOwner'
        assertThat(n.normalize("WrongOwner#getConcept")).isEmpty();
    }
}
