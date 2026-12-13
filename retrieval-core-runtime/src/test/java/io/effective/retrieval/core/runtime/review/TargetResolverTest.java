package io.effective.retrieval.core.runtime.review;

import static io.effective.retrieval.core.runtime.review.ReviewTargetSearchStub.candidate;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.review.Candidate;
import io.effective.retrieval.core.api.model.review.Resolution;
import io.effective.retrieval.core.api.model.review.ResolvedTarget;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 212 (RC1a, T010, US3): unit tests for {@link TargetResolver}'s honest, deterministic
 * resolution against a stub {@link ReviewTargetSearch}. Covers artifactId hit/miss, name exact-FQN vs
 * simple-only, two-FQN collision (no auto-pick), ambiguity capping, path single/multi, and the
 * FQN-above-simple + lexicographic tiebreak ranking. All assertions are exact.
 */
final class TargetResolverTest {

    private static final String GEN = "generation-resolver-test";

    // ── (a) artifactId ───────────────────────────────────────────────────────

    @Test
    void artifactIdHitResolvesExact() {
        GraphSnapshot snapshot = snapshotWith("java.method:svc.PaymentService#charge");
        TargetResolver resolver = new TargetResolver(new ReviewTargetSearchStub());

        ResolvedTarget result = resolver.resolve(snapshot,
                new ReviewTarget("java.method:svc.PaymentService#charge", TargetKind.ARTIFACT_ID));

        assertThat(result.resolution()).isEqualTo(Resolution.EXACT);
        assertThat(result.artifactId()).isEqualTo("java.method:svc.PaymentService#charge");
        assertThat(result.candidates()).isEmpty();
        assertThat(result.candidatesTotal()).isZero();
    }

    @Test
    void artifactIdMissResolvesUnresolved() {
        GraphSnapshot snapshot = snapshotWith("java.method:svc.PaymentService#charge");
        TargetResolver resolver = new TargetResolver(new ReviewTargetSearchStub());

        ResolvedTarget result = resolver.resolve(snapshot,
                new ReviewTarget("java.method:svc.Nonexistent#ghost", TargetKind.ARTIFACT_ID));

        assertThat(result.resolution()).isEqualTo(Resolution.UNRESOLVED);
        assertThat(result.artifactId()).isNull();
        assertThat(result.candidates()).isEmpty();
    }

    // ── (b) name exact-FQN single → EXACT ; simple-only single → INFERRED ─────

    @Test
    void nameExactFqnSingleHitResolvesExact() {
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub().onName(
                "com.acme.svc.PaymentService.charge",
                candidate("svc.PaymentService#charge", "java.method",
                        "com.acme.svc.PaymentService.charge", "svc/PaymentService.java", 42));
        TargetResolver resolver = new TargetResolver(stub);

        ResolvedTarget result = resolver.resolve(emptySnapshot(),
                new ReviewTarget("com.acme.svc.PaymentService.charge", TargetKind.NAME));

        assertThat(result.resolution()).isEqualTo(Resolution.EXACT);
        assertThat(result.artifactId()).isEqualTo("svc.PaymentService#charge");
        assertThat(result.candidates()).isEmpty();
        assertThat(result.candidatesTotal()).isZero();
    }

    @Test
    void nameSimpleOnlySingleHitResolvesInferred() {
        // The query is a simple name; the single hit's qualifiedName does NOT equal the query verbatim,
        // so it is a heuristic (simple-name-only) match ⇒ INFERRED.
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub().onName(
                "charge",
                candidate("svc.PaymentService#charge", "java.method",
                        "com.acme.svc.PaymentService.charge", "svc/PaymentService.java", 42));
        TargetResolver resolver = new TargetResolver(stub);

        ResolvedTarget result = resolver.resolve(emptySnapshot(),
                new ReviewTarget("charge", TargetKind.NAME));

        assertThat(result.resolution()).isEqualTo(Resolution.INFERRED);
        assertThat(result.artifactId()).isEqualTo("svc.PaymentService#charge");
    }

    // ── (c) name two-FQN collision → AMBIGUOUS with BOTH candidates, NO auto-pick

    @Test
    void nameTwoFqnCollisionResolvesAmbiguousWithBothCandidatesAndNoAutoPick() {
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub().onName(
                "charge",
                candidate("b.svc.Billing#charge", "java.method",
                        "com.acme.b.Billing.charge", "b/Billing.java", 10),
                candidate("a.svc.Payment#charge", "java.method",
                        "com.acme.a.Payment.charge", "a/Payment.java", 20));
        TargetResolver resolver = new TargetResolver(stub);

        ResolvedTarget result = resolver.resolve(emptySnapshot(),
                new ReviewTarget("charge", TargetKind.NAME));

        assertThat(result.resolution()).isEqualTo(Resolution.AMBIGUOUS);
        assertThat(result.artifactId()).as("must NOT auto-pick a winner on a multi-hit").isNull();
        assertThat(result.candidatesTotal()).isEqualTo(2);
        assertThat(result.candidatesOmitted()).isZero();
        // Both candidates retained, ordered by the lexicographic tiebreak on artifactId.
        assertThat(result.candidates()).extracting(Candidate::artifactId)
                .containsExactly("a.svc.Payment#charge", "b.svc.Billing#charge");
    }

    // ── (d) ambiguity cap: 12 candidates → size 10, omitted 2, total 12 ───────

    @Test
    void nameTwelveCandidatesCapsAtTenWithExactOmittedAndTotal() {
        List<Candidate> twelve = new ArrayList<>();
        // Register in a SHUFFLED, non-lexicographic order (11,10,...,0) so the asserted 00..09 output
        // proves the resolver's own lexicographic sort drives the result, not the input order.
        for (int i = 11; i >= 0; i--) {
            String id = String.format("id-%02d", i);
            twelve.add(candidate(id, "java.method", "pkg.Type.method", "pkg/Type.java", i + 1));
        }
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub()
                .onName("method", twelve.toArray(new Candidate[0]));
        TargetResolver resolver = new TargetResolver(stub);

        ResolvedTarget result = resolver.resolve(emptySnapshot(),
                new ReviewTarget("method", TargetKind.NAME));

        assertThat(result.resolution()).isEqualTo(Resolution.AMBIGUOUS);
        assertThat(result.candidates()).hasSize(10);
        assertThat(result.candidatesOmitted()).isEqualTo(2);
        assertThat(result.candidatesTotal()).isEqualTo(12);
        assertThat(result.candidates()).extracting(Candidate::artifactId)
                .containsExactly("id-00", "id-01", "id-02", "id-03", "id-04",
                        "id-05", "id-06", "id-07", "id-08", "id-09");
    }

    // ── (e) path single → EXACT ; path multi → AMBIGUOUS ─────────────────────

    @Test
    void pathSingleExactMatchResolvesExact() {
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub().onPath(
                "svc/PaymentService.java",
                candidate("svc.PaymentService", "java.class", "com.acme.svc.PaymentService",
                        "svc/PaymentService.java", 1));
        TargetResolver resolver = new TargetResolver(stub);

        ResolvedTarget result = resolver.resolve(emptySnapshot(),
                new ReviewTarget("svc/PaymentService.java", TargetKind.PATH));

        assertThat(result.resolution()).isEqualTo(Resolution.EXACT);
        assertThat(result.artifactId()).isEqualTo("svc.PaymentService");
    }

    @Test
    void pathMultiMatchResolvesAmbiguous() {
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub().onPath(
                "PaymentService.java",
                candidate("b.PaymentService", "java.class", "com.b.PaymentService",
                        "b/PaymentService.java", 1),
                candidate("a.PaymentService", "java.class", "com.a.PaymentService",
                        "a/PaymentService.java", 1));
        TargetResolver resolver = new TargetResolver(stub);

        ResolvedTarget result = resolver.resolve(emptySnapshot(),
                new ReviewTarget("PaymentService.java", TargetKind.PATH));

        assertThat(result.resolution()).isEqualTo(Resolution.AMBIGUOUS);
        assertThat(result.artifactId()).isNull();
        assertThat(result.candidatesTotal()).isEqualTo(2);
        assertThat(result.candidates()).extracting(Candidate::artifactId)
                .containsExactly("a.PaymentService", "b.PaymentService");
    }

    @Test
    void pathNoMatchResolvesUnresolved() {
        TargetResolver resolver = new TargetResolver(new ReviewTargetSearchStub());

        ResolvedTarget result = resolver.resolve(emptySnapshot(),
                new ReviewTarget("ghost/None.java", TargetKind.PATH));

        assertThat(result.resolution()).isEqualTo(Resolution.UNRESOLVED);
        assertThat(result.artifactId()).isNull();
    }

    // ── (f) FQN-above-simple ranking + lexicographic tiebreak deterministic ──

    @Test
    void rankingPlacesExactFqnAboveSimpleAndTiebreaksLexicographically() {
        // Three hits for an FQN query: one exact-FQN (z-id, lexicographically LAST) and two simple-only
        // (a-id, m-id). The exact-FQN must rank FIRST despite its id sorting last; the two simple-only
        // hits then follow in lexicographic id order.
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub().onName(
                "com.acme.Type.run",
                candidate("a-id", "java.method", "other.Type.run", "a.java", 1),
                candidate("z-id", "java.method", "com.acme.Type.run", "z.java", 9),
                candidate("m-id", "java.method", "another.Type.run", "m.java", 5));
        TargetResolver resolver = new TargetResolver(stub);

        ResolvedTarget result = resolver.resolve(emptySnapshot(),
                new ReviewTarget("com.acme.Type.run", TargetKind.NAME));

        assertThat(result.resolution()).isEqualTo(Resolution.AMBIGUOUS);
        // FR-018: even when exactly one of several hits is an exact-FQN, the resolver MUST NOT auto-pick
        // it — the verdict stays AMBIGUOUS with a null artifactId.
        assertThat(result.artifactId()).as("must not auto-pick the lone exact-FQN among many").isNull();
        assertThat(result.candidates()).extracting(Candidate::artifactId)
                .containsExactly("z-id", "a-id", "m-id");
    }

    @Test
    void pathSingleNormalizedHitResolvesInferred() {
        // The query is a suffix path; the single hit's sourcePath does NOT equal the query verbatim, so
        // it is a heuristic (normalized/suffix) match ⇒ INFERRED (the path analog of the name case).
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub().onPath(
                "PaymentService.java",
                candidate("java.class:svc.PaymentService", "java.class", "com.acme.svc.PaymentService",
                        "src/main/java/com/acme/svc/PaymentService.java", 1));
        TargetResolver resolver = new TargetResolver(stub);

        ResolvedTarget result = resolver.resolve(emptySnapshot(),
                new ReviewTarget("PaymentService.java", TargetKind.PATH));

        assertThat(result.resolution()).isEqualTo(Resolution.INFERRED);
        assertThat(result.artifactId()).isEqualTo("java.class:svc.PaymentService");
    }

    @Test
    void duplicateArtifactIdWithOneExactRowResolvesExactRegardlessOfOrder() {
        // The same artifactId is returned twice: once as a simple-name (inexact) row, once as the
        // exact-FQN row, with the inexact row FIRST. De-dup must be order-independent and upgrade the
        // classification to EXACT (and collapse to a single hit ⇒ resolved, not ambiguous).
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub().onName(
                "com.acme.Type.run",
                candidate("java.method:t.Type#run", "java.method", "Type.run", "Type.java", 5),
                candidate("java.method:t.Type#run", "java.method", "com.acme.Type.run", "Type.java", 5));
        TargetResolver resolver = new TargetResolver(stub);

        ResolvedTarget result = resolver.resolve(emptySnapshot(),
                new ReviewTarget("com.acme.Type.run", TargetKind.NAME));

        assertThat(result.resolution()).isEqualTo(Resolution.EXACT);
        assertThat(result.artifactId()).isEqualTo("java.method:t.Type#run");
        assertThat(result.candidates()).isEmpty();
    }

    @Test
    void resolveAllPreservesInputOrderAcrossMixedKinds() {
        GraphSnapshot snapshot = snapshotWith("java.class:svc.Known");
        ReviewTargetSearchStub stub = new ReviewTargetSearchStub().onName(
                "com.acme.Known",
                candidate("svc.Known", "java.class", "com.acme.Known", "Known.java", 1));
        TargetResolver resolver = new TargetResolver(stub);

        List<ResolvedTarget> results = resolver.resolveAll(snapshot, List.of(
                new ReviewTarget("java.class:svc.Known", TargetKind.ARTIFACT_ID),
                new ReviewTarget("com.acme.Known", TargetKind.NAME),
                new ReviewTarget("ghost", TargetKind.NAME)));

        assertThat(results).hasSize(3);
        assertThat(results.get(0).resolution()).isEqualTo(Resolution.EXACT);
        assertThat(results.get(0).input().kind()).isEqualTo(TargetKind.ARTIFACT_ID);
        assertThat(results.get(1).resolution()).isEqualTo(Resolution.EXACT);
        assertThat(results.get(2).resolution()).isEqualTo(Resolution.UNRESOLVED);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static GraphSnapshot emptySnapshot() {
        return new GraphSnapshotStore().build(GEN, GEN, List.of(), List.of());
    }

    private static GraphSnapshot snapshotWith(String artifactId) {
        Evidence evidence = new Evidence("test", "src/Foo.java", 1, 2, "snip", "fixture", Confidence.EXACT);
        String kind = artifactId.substring(0, artifactId.indexOf(':'));
        Artifact artifact = new Artifact(artifactId, kind, "root", "name", "name", "name",
                "name", "src/Foo.java", Map.of(), "test", GEN, List.of(evidence));
        List<Link> links = List.of();
        return new GraphSnapshotStore().build(GEN, GEN, List.of(artifact), links);
    }
}
