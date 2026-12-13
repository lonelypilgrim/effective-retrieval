package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.artifact;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.graph;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.links;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.reaches;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.registry;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T030 / FR-014, FR-015) — the two answers that are neither yes nor no, and why keeping
 * them apart is the whole point.
 *
 * <p><strong>{@code SUBJECT_NOT_FOUND} is the most common non-confirmation on real agent output.</strong>
 * On the pinned 47-claim corpus, 10 of 47 claims named something that is not in the index at all —
 * four of them entities the source documents' flagship vignettes rest on. Answering those with
 * {@code REFUTED} would report a fact about the program when the truth is a fact about the index;
 * answering them with {@code NOT_IN_GRAPH} would bury an actionable "you named the wrong thing"
 * under a posture caveat. It is decisive precisely because the caller can act on it.
 *
 * <p><strong>{@code NOT_REPRESENTABLE} is the dead end.</strong> Everything resolved, and the graph
 * still cannot decide the property. The measured corpus produced ZERO of these, which is why the
 * verdict must never become a dumping ground for cases that are really absences — a
 * {@code NOT_REPRESENTABLE} that should have been {@code NOT_IN_GRAPH} hides a posture the caller
 * needs.
 */
class UnresolvedSubjectTest {

    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    // ===== FR-014: absent means absent from the INDEX, not false about the program =====

    @Test
    void anAbsentSubjectIsNotFoundRatherThanRefuted() {
        GraphSnapshot g = graph(List.of(artifact("java.class:svc", "java.class", "Svc", "app.Svc")),
                List.of());
        ClaimResult r = evaluate(g, ClaimFixtures.hasKind("PatientResource", "java.class"));

        assertThat(r.verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        assertThat(r.posture())
                .describedAs("posture answers 'does absence mean anything?'; there is no absence here, "
                        + "only a name that matched nothing")
                .isNull();
        assertThat(r.subject().resolution()).isEqualTo(ClaimReference.Resolution.UNRESOLVED);
        assertThat(r.subject().candidatesTotal()).isZero();
        assertThat(r.subject().resolvedId()).isNull();
        assertThat(r.reason()).contains("PatientResource").contains("absent from the index");
    }

    @Test
    void anAbsentSubjectIsNotFoundForEveryPredicateNotJustOne() {
        GraphSnapshot g = graph(List.of(artifact("java.class:svc", "java.class", "Svc", "app.Svc")),
                List.of());
        assertThat(evaluate(g, links("Ghost", "writes", "app.Svc")).verdict())
                .isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        assertThat(evaluate(g, ClaimFixtures.linksInbound("Ghost", "tests")).verdict())
                .isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        assertThat(evaluate(g, reaches("Ghost", "app.Svc", null, List.of())).verdict())
                .isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        assertThat(evaluate(g, dependsOnlyOn("Ghost", "app")).verdict())
                .describedAs("the inherited predicates take the same path")
                .isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
    }

    // ===== FR-014: a two-endpoint predicate must say WHICH endpoint failed =====

    @Test
    void anUnresolvedObjectNamesTheObjectAndNotTheSubject() {
        // Both endpoints are references and both can fail. A caller reading "'X' is absent" cannot
        // tell which half of their claim to fix — and when the two refs are spelled the same (a
        // self-link assertion) the string is genuinely ambiguous, not merely terse.
        GraphSnapshot g = graph(List.of(artifact("java.class:svc", "java.class", "Svc", "app.Svc")),
                List.of());
        ClaimResult r = evaluate(g, links("app.Svc", "writes", "public.ghost_table"));

        assertThat(r.verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        assertThat(r.reason())
                .describedAs("FR-014: name the failing endpoint by role, not only by ref")
                .contains("object")
                .contains("public.ghost_table");
        assertThat(r.subject().resolution())
                .describedAs("the subject DID resolve; its disclosure must say so")
                .isEqualTo(ClaimReference.Resolution.EXACT);
        assertThat(r.subject().resolvedId()).isEqualTo("java.class:svc");
        assertThat(r.object().resolution()).isEqualTo(ClaimReference.Resolution.UNRESOLVED);
        assertThat(r.object().resolvedId()).isNull();
    }

    @Test
    void anUnresolvedSubjectNamesTheSubjectEvenWhenTheObjectIsAlsoAbsent() {
        GraphSnapshot g = graph(List.of(artifact("java.class:svc", "java.class", "Svc", "app.Svc")),
                List.of());
        ClaimResult r = evaluate(g, links("GhostA", "writes", "GhostB"));

        assertThat(r.verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        assertThat(r.reason())
                .describedAs("the subject is checked first, so the subject is what is reported — "
                        + "reporting both would make the caller fix two things to learn about one")
                .contains("subject").contains("GhostA");
        assertThat(r.reason()).doesNotContain("GhostB");
    }

    @Test
    void anUnresolvedObjectOnAPathClaimAlsoNamesTheObject() {
        GraphSnapshot g = graph(List.of(artifact("java.class:svc", "java.class", "Svc", "app.Svc")),
                List.of());
        ClaimResult r = evaluate(g, reaches("app.Svc", "public.ghost_table", 3, List.of()));

        assertThat(r.verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        assertThat(r.reason()).contains("object").contains("public.ghost_table");
        assertThat(r.object().resolution()).isEqualTo(ClaimReference.Resolution.UNRESOLVED);
    }

    @Test
    void aResolvedObjectThatSimplyHasNoSuchLinkIsAnAbsenceNotAMissingEndpoint() {
        // The contrast that makes the previous three tests mean something: both endpoints exist, so
        // this is a genuine absence and takes a posture, not a not-found.
        GraphSnapshot g = graph(List.of(
                artifact("java.class:svc", "java.class", "Svc", "app.Svc"),
                artifact("db.table:visit", "db.table", "visit", "public.visit")), List.of());
        ClaimResult r = evaluate(g, links("app.Svc", "writes", "public.visit"));

        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_IN_GRAPH);
        assertThat(r.posture())
                .describedAs("the fixture registry declares 'writes' without asserting completeness, "
                        + "so the absence licenses nothing")
                .isEqualTo(NegativeClaimPosture.OPEN);
        assertThat(r.subject().resolvedId()).isEqualTo("java.class:svc");
    }

    // ===== FR-015: resolved but undecidable is NOT_REPRESENTABLE, never REFUTED =====

    @Test
    void aRelationTheSchemaDoesNotHaveIsNotRepresentableRatherThanAbsent() {
        // "Does A `frobnicates` B?" is not the same question as "A does not frobnicate B". The first
        // has no answer in this schema; the second would be a claim about the program.
        GraphSnapshot g = graph(List.of(
                artifact("java.class:svc", "java.class", "Svc", "app.Svc"),
                artifact("db.table:visit", "db.table", "visit", "public.visit")), List.of());
        ClaimResult r = evaluate(g, links("app.Svc", "frobnicates", "public.visit"));

        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_REPRESENTABLE);
        assertThat(r.posture())
                .describedAs("there is no relation to be complete or incomplete about")
                .isNull();
        assertThat(r.reason()).contains("frobnicates").contains("not declared in the registry");
    }

    @Test
    void aSubjectCarryingNoLayerSignalIsNotRepresentableRatherThanRefuted() {
        // The artifact resolves. It simply carries neither a module nor an architectural role, so the
        // graph cannot say whether it lives in 'api'. Answering REFUTED would assert it does not.
        Artifact bare = new Artifact("java.class:bare", "java.class", "root", "Bare", "app.Bare",
                "Bare", "Bare", "app/Bare.java:1", Map.of(), "test", "g",
                List.of(ClaimFixtures.ev("app/Bare.java", 1)));
        ClaimResult r = evaluate(graph(List.of(bare), List.of()), livesInLayer("app.Bare", "api"));

        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_REPRESENTABLE);
        assertThat(r.reason()).contains("no representable module or architectural-role signal");
    }

    @Test
    void aModuleWithNoModuleNodeIsNotRepresentableRatherThanCycleFree() {
        // The dangerous default: "I found no cycle" reads as "there is no cycle". With no module node
        // there was nothing to look in, and a CONFIRMED here would be a vacuous all-clear.
        GraphSnapshot g = graph(List.of(artifact("java.class:svc", "java.class", "Svc", "app.Svc")),
                List.of());
        ClaimResult r = evaluator.evaluate(g, registry(), null, noCycle("app.Svc"));

        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_REPRESENTABLE);
        assertThat(r.reason()).contains("cannot determine cycle membership");
    }

    @Test
    void aMalformedClaimIsAPerClaimDiagnosticNotABatchFailure() {
        GraphSnapshot g = graph(List.of(artifact("java.class:svc", "java.class", "Svc", "app.Svc")),
                List.of());
        ClaimResult r = evaluate(g, new FactClaim(ClaimPredicate.LINKS, ClaimReference.of("app.Svc"),
                ClaimReference.of("public.visit"), null, List.of(), null, null, null));

        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_REPRESENTABLE);
        assertThat(r.reason()).contains("requires 'edgeType'");
        assertThat(r.evidence())
                .describedAs("FR-023 holds even here: a diagnostic verdict still carries its marker")
                .hasSize(1);
    }

    @Test
    void anUndecidableVerdictIsNeverASilentRefutation() {
        // The single property this whole section defends, stated once against every case above.
        GraphSnapshot g = graph(List.of(
                artifact("java.class:svc", "java.class", "Svc", "app.Svc"),
                artifact("db.table:visit", "db.table", "visit", "public.visit")), List.of());
        List<FactClaim> undecidable = List.of(
                links("app.Svc", "frobnicates", "public.visit"),
                links("Ghost", "writes", "public.visit"),
                links("app.Svc", "writes", "Ghost"),
                new FactClaim(ClaimPredicate.LINKS, ClaimReference.of("app.Svc"),
                        ClaimReference.of("public.visit"), null, List.of(), null, null, null));
        for (FactClaim c : undecidable) {
            assertThat(evaluate(g, c).verdict())
                    .describedAs("%s", c.predicate().token())
                    .isNotEqualTo(ClaimVerdict.REFUTED);
        }
    }

    // ===== helpers =====

    private ClaimResult evaluate(GraphSnapshot g, FactClaim claim) {
        return evaluator.evaluate(g, registry(), null, claim);
    }

    private static FactClaim dependsOnlyOn(String subject, String allowed) {
        return new FactClaim(ClaimPredicate.DEPENDS_ONLY_ON, ClaimReference.of(subject), null, null,
                List.of(), null, allowed, null);
    }

    private static FactClaim livesInLayer(String subject, String layer) {
        return new FactClaim(ClaimPredicate.LIVES_IN_LAYER, ClaimReference.of(subject), null, null,
                List.of(), null, layer, null);
    }

    private static FactClaim noCycle(String subject) {
        return new FactClaim(ClaimPredicate.NO_CYCLE, ClaimReference.of(subject), null, null,
                List.of(), null, "", null);
    }
}
