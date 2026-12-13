package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T020 / FR-023): evidence is 1..3 items and NEVER empty, in exactly two shapes.
 *
 * <p>An empty evidence list would be indistinguishable from a bug, so "no evidence" and "evidence
 * not applicable" are the same shape here: a structural marker that says which it is. Every negative
 * verdict takes that shape by definition — an absence has no witness to cite.
 */
class ClaimEvidenceShapeTest {

    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    @Test
    void everyVerdictCarriesBetweenOneAndThreeEvidenceItems() {
        GraphSnapshot g = graph(List.of(
                artifact("java.method:a", "java.method", "a", "app.A#a()"),
                artifact("db.table:t", "db.table", "t", "public.t")),
                List.of(link("java.method:a", "db.table:t", "writes")));
        List<FactClaim> mixed = List.of(
                hasKind("a", "java.method"),          // CONFIRMED
                hasKind("a", "db.table"),             // REFUTED
                links("a", "writes", "t"),            // CONFIRMED
                links("a", "calls", "t"),             // NOT_IN_GRAPH
                hasKind("ghost", "java.method"),      // SUBJECT_NOT_FOUND
                reaches("a", "t", 0, null));          // NOT_REPRESENTABLE (bad bound)
        for (FactClaim c : mixed) {
            ClaimResult r = evaluator.evaluate(g, registry(), null, c);
            assertThat(r.evidence())
                    .describedAs("verdict %s must carry 1..3 evidence items", r.verdict())
                    .isNotEmpty().hasSizeLessThanOrEqualTo(FactClaim.MAX_EVIDENCE_PER_RESULT);
        }
    }

    @Test
    void everyNegativeVerdictCarriesExactlyOneStructuralMarker() {
        GraphSnapshot g = graph(List.of(
                artifact("java.method:a", "java.method", "a", "app.A#a()"),
                artifact("db.table:t", "db.table", "t", "public.t")), List.of());
        ClaimResult r = evaluator.evaluate(g, registry(), null, links("a", "writes", "t"));
        assertThat(r.evidence()).hasSize(1);
        assertThat(r.evidence().get(0).structural()).isTrue();
        assertThat(r.evidence().get(0).detail()).isNotBlank();
        assertThat(r.evidence().get(0).sourcePath()).isNull();
    }

    /**
     * The reachable version of "nothing to cite".
     *
     * <p>An artifact with an EMPTY evidence list turns out to be impossible: {@code Artifact} enforces
     * non-empty evidence at construction ("artifact evidence is required"), which is constitution
     * Principle II holding at the model boundary rather than at review time. So the case FR-023
     * actually has to handle is narrower and real — evidence that exists but carries no source
     * location (no path, no line range), as structural and synthesized facts do.
     */
    @Test
    void aConfirmedFactWhoseEvidenceHasNoSourceLocationStillCarriesAMarker() {
        Evidence noLocation = new Evidence("test", null, null, null, null, "synthesized fact",
                Confidence.INFERRED);
        Artifact bare = new Artifact("java.class:bare", "java.class", "api", "Bare", "app.Bare",
                "Bare", "Bare", "api/Bare.java", Map.of(), "test", "g", List.of(noLocation));
        GraphSnapshot g = graph(List.of(bare), List.of());
        ClaimResult r = evaluator.evaluate(g, registry(), null, hasKind("Bare", "java.class"));
        assertThat(r.verdict().name()).isEqualTo("CONFIRMED");
        assertThat(r.evidence()).hasSize(1);
        assertThat(r.evidence().get(0).structural())
                .describedAs("a confirmed fact with no citable location says so, rather than "
                        + "emitting a location-shaped item with null fields")
                .isTrue();
    }

    // Feature 321 (T038 / TQ-001): the ClaimEvidence CONSTRUCTOR invariants -- the two shapes not
    // mixing, incomplete source locations, inverted ranges -- are asserted where the record lives, in
    // ClaimReferenceAndEvidenceTest (retrieval-core-api). A duplicate here tested the same three
    // branches under a different module and would have had to be edited twice, which is how the two
    // copies drift apart. This suite keeps only what is genuinely about the EVALUATOR: which shape it
    // emits, for which verdict, and how many.
}
