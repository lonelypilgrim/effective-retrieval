package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 369 (FR-017, final-review finding 4) — the SHIPPED resolver and the PRICED resolver are
 * one, asserted rather than commented.
 *
 * <p><strong>Why this class exists.</strong> The measurement priced
 * {@link QueryGroundingEvaluator#resolve}, which is oracled against the private
 * {@code RetrievalService.match} by reflection. The ship reads
 * {@link LuceneArtifactSearch#identifierPresent} — a {@code TermQuery} on the {@code *_NORMALIZED}
 * keyword fields. Those are two implementations, and until this class landed the only thing binding
 * them was a javadoc sentence. {@code IndexVocabularyEnumerator}'s own javadoc warns that reading the
 * normalized fields "would silently measure a different predicate" — and the normalized fields are
 * precisely what the ship reads, so the warning applies to the ship and had to be discharged.
 *
 * <p><strong>The equivalence asserted, three ways at once:</strong>
 * {@code identifierPresent(t) == evaluator.resolves(t) == (∃ a ∈ V : match(a, t) ∈ {EXACT, PROBE@1.0})}
 * over one small {@link LuceneArtifactSearch} holding the same vocabulary the evaluator is handed.
 *
 * <p><strong>The one divergence class, pinned rather than papered over.</strong> Lucene writes
 * {@code trim().toLowerCase(Locale.ROOT)} ({@code LuceneIndexSchema.java:255-257}); {@code match}
 * compares {@code toLowerCase()} with no trim. The trim is unreachable on {@code id} and
 * {@code name} — {@code Artifact}'s compact constructor already trims both
 * ({@code Artifact.java:27,36,71-76}) — so the ONLY field on which the two can disagree is
 * {@code qualifiedName}, which the record passes through raw. That case is asserted below, together
 * with its DIRECTION: the ship resolves where the priced predicate does not, so the ship is SILENT
 * where the measurement would have fired. Both priced metrics count FIRES ({@code FA}, {@code GF}),
 * so this divergence can only lower them; it cannot inflate either, and it cannot make the signal
 * assert a grounding absence it did not examine.
 *
 * <p>The locale half of the same gap is asserted directly rather than reasoned about: the records
 * stamp {@code jvmDefaultLocale}, and a JVM whose default locale makes {@code toLowerCase()} differ
 * from {@code toLowerCase(Locale.ROOT)} (tr, az, lt) would silently change the priced predicate. The
 * last cell fails loudly there instead.
 */
class QueryGroundingShippedResolverOracleTest {

    private static final String GENERATION = "generation-369-shipped-resolver";

    /** The qualifiedName that is NOT trimmed by the record, and so is the whole divergence class. */
    private static final String SPACED_QUALIFIED_NAME = "  org.openmrs.api.SpacedFacade  ";

    private LuceneArtifactSearch search;
    private QueryGroundingEvaluator evaluator;
    private QueryGroundingOracle oracle;
    private List<Artifact> vocabulary;

    @BeforeEach
    void buildOneVocabularyForAllThreeResolvers() {
        vocabulary = new ArrayList<>(QueryGroundingFixtures.vocabulary());
        vocabulary.add(spacedQualifiedName());
        search = new LuceneArtifactSearch();
        search.index(vocabulary, GENERATION);
        evaluator = new QueryGroundingEvaluator(vocabulary);
        oracle = new QueryGroundingOracle();
    }

    @Test
    void allThreeResolversAgreeOnAnIdHitANameHitAndAQualifiedNameHit() {
        // `java.class:org.openmrs.api.orderserviceimpl` is the fixture artifact whose id is already
        // lowercase, so it is the only reachable EXACT/id branch.
        assertAllThreeAgree("java.class:org.openmrs.api.orderserviceimpl", true);
        assertAllThreeAgree("patientservice", true);
        assertAllThreeAgree("org.openmrs.api.patientservice", true);
    }

    @Test
    void allThreeResolversAgreeThatACONTAINMENTONLYTokenIsABSENT() {
        // The load-bearing negative. `order` is a substring of OrderFrequency and of
        // OrderServiceImpl, in name, qualifiedName and id. If the ship had drifted to a containment
        // test, `order` would resolve and the signal would be silent almost everywhere for a reason
        // that has nothing to do with grounding.
        assertAllThreeAgree("order", false);
        assertAllThreeAgree("service", false);
        assertAllThreeAgree("frequency", false);
        assertAllThreeAgree("patient", false);
    }

    @Test
    void allThreeResolversAgreeThatAnAbsentTokenIsABSENT() {
        assertAllThreeAgree("pharmacydispenseservice", false);
        assertAllThreeAgree("billingledgerentry", false);
    }

    @Test
    void theShippedResolverIsBLANKSAFEExactlyAsThePricedOneIs() {
        assertThat(search.identifierPresent(null)).isFalse();
        assertThat(evaluator.resolves(null)).isFalse();
        assertAllThreeAgree("   ", false);
    }

    @Test
    void theONLYDivergenceIsATrimmedQualifiedNameAndItCanOnlySILENCETheSignal() {
        String token = SPACED_QUALIFIED_NAME.trim().toLowerCase(Locale.ROOT);

        // Lucene normalizes the stored qualifiedName with trim(); `match` does not, so the priced
        // predicate does not see this artifact under this token.
        assertThat(search.identifierPresent(token))
                .as("the SHIPPED resolver reads the trimmed normalized field").isTrue();
        assertThat(evaluator.resolves(token))
                .as("the PRICED resolver compares an untrimmed qualifiedName").isFalse();
        assertThat(oracle.productionMatchArtifact(vocabulary, token))
                .as("and production `match` agrees with the priced resolver, which is what makes "
                        + "this a ship-vs-measurement gap and not an evaluator bug").isNull();

        // The direction, asserted rather than argued: `resolves` false + `identifierPresent` true
        // means the ship finds a grounding anchor the measurement did not, so the ship stays SILENT
        // on a query the measurement would have counted as a FIRE. FA and GF both count fires, so
        // no divergence of this shape can inflate either.
        assertThat(evaluator.resolves(token)).isFalse();
        assertThat(search.identifierPresent(token)).isTrue();

        // And it is genuinely the ONLY divergence: over every identifier in the vocabulary and every
        // token the cells above use, the two resolvers agree except on this one.
        List<String> divergent = new ArrayList<>();
        for (Artifact artifact : vocabulary) {
            for (String identifier : List.of(artifact.id(), artifact.name(),
                    artifact.qualifiedName() == null ? "" : artifact.qualifiedName())) {
                String candidate = identifier.trim().toLowerCase(Locale.ROOT);
                if (candidate.isEmpty()) {
                    continue;
                }
                if (search.identifierPresent(candidate) != evaluator.resolves(candidate)) {
                    divergent.add(candidate);
                }
            }
        }
        assertThat(divergent)
                .as("the complete divergence set over every stored identifier")
                .containsOnly(token);
    }

    @Test
    void theJvmDefaultLocaleDoesNotChangeThePricedPredicateUnderneathTheMeasurement() {
        // `match` lowercases with the no-arg toLowerCase(); Lucene uses Locale.ROOT. Under tr, az or
        // lt those differ on dotted/dotless I, and the priced predicate would silently become a
        // different predicate. The records stamp `jvmDefaultLocale` so the premise is visible; this
        // cell makes it CHECKED rather than merely visible.
        for (Artifact artifact : vocabulary) {
            for (String identifier : List.of(artifact.id(), artifact.name(),
                    artifact.qualifiedName() == null ? "" : artifact.qualifiedName())) {
                assertThat(identifier.toLowerCase())
                        .as("default locale %s must lowercase %s the same as Locale.ROOT",
                                Locale.getDefault(), identifier)
                        .isEqualTo(identifier.toLowerCase(Locale.ROOT));
            }
        }
        assertThat("PATIENTSERVICE".toLowerCase()).isEqualTo("PATIENTSERVICE".toLowerCase(Locale.ROOT));
    }

    /** The three-way assertion: shipped resolver, priced resolver, and production `match` itself. */
    private void assertAllThreeAgree(String token, boolean expected) {
        assertThat(search.identifierPresent(token))
                .as("SHIPPED LuceneArtifactSearch.identifierPresent(%s)", token).isEqualTo(expected);
        assertThat(evaluator.resolves(token))
                .as("PRICED QueryGroundingEvaluator.resolves(%s)", token).isEqualTo(expected);
        assertThat(oracle.productionMatchArtifact(vocabulary, token) != null)
                .as("PRODUCTION RetrievalService.match(_, %s) in {EXACT, PROBE@1.0}", token)
                .isEqualTo(expected);
    }

    private static Artifact spacedQualifiedName() {
        Evidence evidence = new Evidence("java-source", "SpacedFacade.java", 1, 2, "SpacedFacade",
                "t", Confidence.EXACT);
        return new Artifact("java.class:org.openmrs.api.SpacedFacade", "java.class", "root",
                "SpacedFacade", SPACED_QUALIFIED_NAME, "summary", "text", "SpacedFacade.java:L1",
                Map.of(), "java-source", GENERATION, List.of(evidence));
    }
}
