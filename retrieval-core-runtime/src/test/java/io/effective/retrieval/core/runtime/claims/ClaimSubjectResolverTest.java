package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.artifact;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.graph;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimReference.Resolution;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T039a / FR-017) — the resolution ladder, tested directly.
 *
 * <p>Every claim verdict is downstream of this class, and until now it had no test of its own: it was
 * exercised only through predicates, where a resolution bug and an evaluation bug are indistinguishable
 * in the failure. The ladder is where the surface's honesty is actually decided, so it is pinned here.
 *
 * <p><strong>Resolution never picks.</strong> It reports every candidate and how it matched; the
 * existential rule lives at the call sites, which may only return a negative when every candidate
 * disagrees. That split is what makes an ambiguous answer auditable instead of a guess — the caller
 * sees {@code AMBIGUOUS}, the count, and which candidate actually witnessed the verdict.
 */
class ClaimSubjectResolverTest {

    // ===== the ladder: id, then qualified name, then simple name =====

    @Test
    void anExactArtifactIdWins() {
        GraphSnapshot g = graph(List.of(
                artifact("java.class:svc", "java.class", "Svc", "app.Svc")), List.of());
        ClaimSubjectResolver.Resolved r = resolve(g, "java.class:svc");
        assertThat(r.resolution()).isEqualTo(Resolution.EXACT);
        assertThat(r.candidateIds()).containsExactly("java.class:svc");
        assertThat(r.total()).isEqualTo(1);
    }

    @Test
    void aUniqueQualifiedNameIsExactWhileAUniqueSimpleNameIsOnlyInferred() {
        // The distinction is the caller's to act on: an FQN match is what they asked for; a simple-name
        // match is the resolver deciding they probably meant the one thing that has that name.
        GraphSnapshot g = graph(List.of(
                artifact("java.class:svc", "java.class", "Svc", "app.Svc")), List.of());
        assertThat(resolve(g, "app.Svc").resolution()).isEqualTo(Resolution.EXACT);
        assertThat(resolve(g, "Svc").resolution()).isEqualTo(Resolution.INFERRED);
    }

    @Test
    void aQualifiedNameOutranksASimpleNameThatWouldAlsoMatch() {
        // 'Svc' is BOTH the simple name of app.Svc and (contrived) the qualified name of another
        // artifact. The qualified-name rung is checked first, so the more specific match wins.
        GraphSnapshot g = graph(List.of(
                artifact("java.class:a", "java.class", "Svc", "app.Svc"),
                artifact("java.class:b", "java.class", "Other", "Svc")), List.of());
        ClaimSubjectResolver.Resolved r = resolve(g, "Svc");
        assertThat(r.resolution()).isEqualTo(Resolution.EXACT);
        assertThat(r.candidateIds()).containsExactly("java.class:b");
    }

    @Test
    void lookupIsCaseInsensitiveOnBothNameRungs() {
        GraphSnapshot g = graph(List.of(
                artifact("java.class:svc", "java.class", "Svc", "app.Svc")), List.of());
        assertThat(resolve(g, "APP.SVC").candidateIds()).containsExactly("java.class:svc");
        assertThat(resolve(g, "svc").candidateIds()).containsExactly("java.class:svc");
    }

    @Test
    void aNameMatchingNothingIsUnresolvedRatherThanAnEmptyExactMatch() {
        GraphSnapshot g = graph(List.of(
                artifact("java.class:svc", "java.class", "Svc", "app.Svc")), List.of());
        ClaimSubjectResolver.Resolved r = resolve(g, "Ghost");
        assertThat(r.resolution()).isEqualTo(Resolution.UNRESOLVED);
        assertThat(r.candidateIds()).isEmpty();
        assertThat(r.isResolved()).isFalse();
    }

    // ===== the member form: Owner.member, which is how agents name methods =====

    @Test
    void aDottedMemberReferenceResolvesToTheMethodItNames() {
        // Found by the T040 corpus replay, and it was the single worst defect in the feature. A real
        // method's qualifiedName is `org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)`,
        // which matches NEITHER the exact-QN rung (the caller does not write the parameter list) nor
        // the simple-name rung (the caller writes Owner.member, not `savePatient`). The engine
        // therefore answered SUBJECT_NOT_FOUND — asserting "this is not in the index" about a method
        // that IS indexed and that ER's own `resolve_symbol` resolves UNIQUELY from the same string.
        //
        // A false SUBJECT_NOT_FOUND is the worst answer this surface can give: it is decisive, it is
        // actionable, and it is wrong. It also put two ER surfaces in disagreement about one name.
        GraphSnapshot g = graph(List.of(
                artifact("java.class:svc", "java.class", "PatientServiceImpl",
                        "org.openmrs.api.impl.PatientServiceImpl"),
                artifact("java.method:save", "java.method", "savePatient",
                        "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)")), List.of());

        ClaimSubjectResolver.Resolved r = resolve(g, "PatientServiceImpl.savePatient");
        assertThat(r.isResolved())
                .describedAs("resolve_symbol resolves this exact string uniquely; check_facts must "
                        + "not disagree with it")
                .isTrue();
        assertThat(r.candidateIds()).containsExactly("java.method:save");
    }

    @Test
    void theHashFormResolvesToo() {
        GraphSnapshot g = graph(List.of(
                artifact("java.method:save", "java.method", "savePatient",
                        "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)")), List.of());
        assertThat(resolve(g, "PatientServiceImpl#savePatient").candidateIds())
                .containsExactly("java.method:save");
        assertThat(resolve(g, "org.openmrs.api.impl.PatientServiceImpl#savePatient").candidateIds())
                .describedAs("a fully-qualified owner must work as well as the simple one")
                .containsExactly("java.method:save");
    }

    /**
     * Feature 456 (diff review, Important 1): a signature-bearing member ref uses resolve_symbol's rule. Only
     * the overload whose stored qualifiedName ends with that spelling (whitespace aside) matches. Before the
     * fold, the new name split made a wrong signature resolve by name alone: INFERRED to the one overload.
     */
    @Test
    void aSignatureFormResolvesOnlyTheOverloadWithThatSpelling() {
        GraphSnapshot g = graph(List.of(
                artifact("java.method:save-patient", "java.method", "savePatient",
                        "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)"),
                artifact("java.method:save-id", "java.method", "savePatient",
                        "org.openmrs.api.impl.PatientServiceImpl#savePatient(Integer)")), List.of());
        assertThat(resolve(g, "PatientServiceImpl#savePatient(Patient)").candidateIds())
                .containsExactly("java.method:save-patient");
        assertThat(resolve(g, "PatientServiceImpl#savePatient( Integer )").candidateIds())
                .containsExactly("java.method:save-id");
        assertThat(resolve(g, "PatientServiceImpl#savePatient").candidateIds())
                .containsExactly("java.method:save-id", "java.method:save-patient");
    }

    @Test
    void aSignatureMatchingNoOverloadStaysUnresolvedRatherThanAPickByName() {
        GraphSnapshot g = graph(List.of(
                artifact("java.method:save-patient", "java.method", "savePatient",
                        "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)")), List.of());
        ClaimSubjectResolver.Resolved r = resolve(g, "PatientServiceImpl#savePatient(Integer)");
        assertThat(r.resolution()).isEqualTo(Resolution.UNRESOLVED);
        assertThat(r.candidateIds()).isEmpty();
    }

    @Test
    void aTypelessSignatureRefStaysUnresolvedBecauseTheMemberRungNeedsAnOwner() {
        // resolveMemberForm skips a form with no type part; a signature does not change that.
        GraphSnapshot g = graph(List.of(
                artifact("java.method:save-patient", "java.method", "savePatient",
                        "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)")), List.of());
        assertThat(resolve(g, "#savePatient(Patient)").resolution()).isEqualTo(Resolution.UNRESOLVED);
    }

    @Test
    void aMemberReferenceDoesNotMatchTheSameMemberNameOnADifferentOwner() {
        // The owner is not decoration. Without this check the member rung would resolve
        // `Anything.savePatient` to every savePatient in the corpus.
        GraphSnapshot g = graph(List.of(
                artifact("java.method:a", "java.method", "savePatient",
                        "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)"),
                artifact("java.method:b", "java.method", "savePatient",
                        "org.openmrs.api.db.hibernate.HibernatePatientDAO#savePatient(Patient)")),
                List.of());

        assertThat(resolve(g, "HibernatePatientDAO.savePatient").candidateIds())
                .containsExactly("java.method:b");
        assertThat(resolve(g, "SomeOtherClass.savePatient").isResolved())
                .describedAs("an owner that owns no such member is genuinely unresolved")
                .isFalse();
    }

    @Test
    void aMemberAmbiguousAcrossTwoOwnersOfTheSameSimpleNameIsDisclosedNotPicked() {
        GraphSnapshot g = graph(List.of(
                artifact("java.method:a", "java.method", "save", "app.one.Svc#save()"),
                artifact("java.method:b", "java.method", "save", "app.two.Svc#save()")), List.of());
        ClaimSubjectResolver.Resolved r = resolve(g, "Svc.save");
        assertThat(r.resolution()).isEqualTo(Resolution.AMBIGUOUS);
        assertThat(r.candidateIds()).containsExactly("java.method:a", "java.method:b");
    }

    @Test
    void theExistingRungsStillWinWhenTheyMatch() {
        // The member rung is a FALLBACK. A dotted string that is a real type FQN must keep resolving
        // as that type rather than being reinterpreted as Owner.member.
        GraphSnapshot g = graph(List.of(
                artifact("java.class:svc", "java.class", "Svc", "app.api.Svc"),
                artifact("java.method:api", "java.method", "Svc", "app.Other#Svc()")), List.of());
        ClaimSubjectResolver.Resolved r = resolve(g, "app.api.Svc");
        assertThat(r.resolution()).isEqualTo(Resolution.EXACT);
        assertThat(r.candidateIds()).containsExactly("java.class:svc");
    }

    @Test
    void aGenuinelyAbsentMemberIsStillNotFound() {
        // The control that keeps the fix from turning every not-found into a match: SC-007 rests on
        // absent things answering SUBJECT_NOT_FOUND, and Util.formatName really is absent.
        GraphSnapshot g = graph(List.of(
                artifact("java.class:svc", "java.class", "Svc", "app.Svc")), List.of());
        assertThat(resolve(g, "Util.formatName").isResolved()).isFalse();
    }

    // ===== ambiguity is reported, never resolved by picking =====

    @Test
    void severalCandidatesAreAllReturnedAndLabelledAmbiguous() {
        GraphSnapshot g = graph(List.of(
                artifact("java.class:a", "java.class", "Helper", "app.one.Helper"),
                artifact("java.class:b", "java.class", "Helper", "app.two.Helper")), List.of());
        ClaimSubjectResolver.Resolved r = resolve(g, "Helper");
        assertThat(r.resolution()).isEqualTo(Resolution.AMBIGUOUS);
        assertThat(r.candidateIds())
                .describedAs("every candidate, so the predicate can evaluate existentially rather than "
                        + "the resolver choosing one")
                .containsExactly("java.class:a", "java.class:b");
        assertThat(r.total()).isEqualTo(2);
    }

    @Test
    void candidatesAreSortedSoTheSameGraphAlwaysAnswersIdentically() {
        // FR-025: insertion order must not reach the wire. Same artifacts, opposite build order.
        GraphSnapshot forward = graph(List.of(
                artifact("java.class:zzz", "java.class", "Helper", "app.z.Helper"),
                artifact("java.class:aaa", "java.class", "Helper", "app.a.Helper")), List.of());
        GraphSnapshot reverse = graph(List.of(
                artifact("java.class:aaa", "java.class", "Helper", "app.a.Helper"),
                artifact("java.class:zzz", "java.class", "Helper", "app.z.Helper")), List.of());

        assertThat(resolve(forward, "Helper").candidateIds())
                .containsExactly("java.class:aaa", "java.class:zzz")
                .isEqualTo(resolve(reverse, "Helper").candidateIds());
    }

    // ===== the caller's kind hint narrows; the asserted kind never does =====

    @Test
    void aKindHintNarrowsAnAmbiguousNameToOneCandidate() {
        GraphSnapshot g = graph(List.of(
                artifact("java.class:v", "java.class", "Visit", "app.Visit"),
                artifact("db.table:v", "db.table", "Visit", "public.visit")), List.of());

        ClaimSubjectResolver.Resolved hinted = resolve(g, "Visit", "db.table");
        assertThat(hinted.resolution())
                .describedAs("narrowing to exactly one candidate is EXACT, not still-ambiguous")
                .isEqualTo(Resolution.EXACT);
        assertThat(hinted.candidateIds()).containsExactly("db.table:v");
        assertThat(resolve(g, "Visit").resolution()).isEqualTo(Resolution.AMBIGUOUS);
    }

    @Test
    void aKindHintMatchingNoCandidateIsUnresolvedNotSilentlyIgnored() {
        // Ignoring an unsatisfiable hint would answer a question the caller did not ask, using an
        // artifact they explicitly excluded.
        GraphSnapshot g = graph(List.of(
                artifact("java.class:v", "java.class", "Visit", "app.Visit")), List.of());
        assertThat(resolve(g, "Visit", "db.table").resolution()).isEqualTo(Resolution.UNRESOLVED);
    }

    @Test
    void aKindHintThatLeavesSeveralCandidatesStaysAmbiguous() {
        GraphSnapshot g = graph(List.of(
                artifact("java.class:a", "java.class", "Helper", "app.one.Helper"),
                artifact("java.class:b", "java.class", "Helper", "app.two.Helper"),
                artifact("db.table:h", "db.table", "Helper", "public.helper")), List.of());
        ClaimSubjectResolver.Resolved r = resolve(g, "Helper", "java.class");
        assertThat(r.resolution()).isEqualTo(Resolution.AMBIGUOUS);
        assertThat(r.candidateIds()).containsExactly("java.class:a", "java.class:b");
    }

    // ===== index state =====

    @Test
    void aLoadedButEmptyIndexIsReportedDistinctlyFromNoIndex() {
        assertThat(new ClaimSubjectResolver(graph(List.of(), List.of())).isEmptyIndex())
                .describedAs("a real, evaluable state that must not be confused with an error")
                .isTrue();
        assertThat(new ClaimSubjectResolver(null).isEmptyIndex())
                .describedAs("no snapshot is NOT an empty index — it is check_facts.not_indexed, and "
                        + "reporting it as 'empty' would put an error on the success envelope")
                .isFalse();
        assertThat(new ClaimSubjectResolver(graph(
                List.of(artifact("java.class:svc", "java.class", "Svc", "app.Svc")), List.of()))
                .isEmptyIndex()).isFalse();
    }

    @Test
    void everyReferenceIsUnresolvedAgainstANullSnapshot() {
        ClaimSubjectResolver.Resolved r =
                new ClaimSubjectResolver(null).resolve(ClaimReference.of("app.Svc"));
        assertThat(r.resolution()).isEqualTo(Resolution.UNRESOLVED);
        assertThat(r.candidateIds()).isEmpty();
    }

    // ===== the disclosure the result carries =====

    @Test
    void theEchoNamesTheWitnessWhenGivenOneAndTheFirstCandidateOtherwise() {
        GraphSnapshot g = graph(List.of(
                artifact("java.class:a", "java.class", "Helper", "app.one.Helper"),
                artifact("java.class:b", "java.class", "Helper", "app.two.Helper")), List.of());
        ClaimSubjectResolver.Resolved r = resolve(g, "Helper");

        ClaimReference witnessed = r.echo(ClaimReference.of("Helper"), "java.class:b");
        assertThat(witnessed.resolvedId())
                .describedAs("on an existential positive, WHICH candidate confirmed it")
                .isEqualTo("java.class:b");
        assertThat(witnessed.candidatesTotal()).isEqualTo(2);
        assertThat(witnessed.resolution()).isEqualTo(Resolution.AMBIGUOUS);

        assertThat(r.echo(ClaimReference.of("Helper"), null).resolvedId())
                .describedAs("with no witness the disclosure still names something concrete, "
                        + "deterministically")
                .isEqualTo("java.class:a");
    }

    @Test
    void anUnresolvedEchoCarriesNoResolvedId() {
        GraphSnapshot g = graph(List.of(
                artifact("java.class:svc", "java.class", "Svc", "app.Svc")), List.of());
        ClaimReference echoed = resolve(g, "Ghost").echo(ClaimReference.of("Ghost"), null);
        assertThat(echoed.resolvedId()).isNull();
        assertThat(echoed.candidatesTotal()).isZero();
        assertThat(echoed.ref())
                .describedAs("the caller's own spelling survives, so the result is readable alone")
                .isEqualTo("Ghost");
    }

    // ===== helpers =====

    private static ClaimSubjectResolver.Resolved resolve(GraphSnapshot g, String ref) {
        return new ClaimSubjectResolver(g).resolve(ClaimReference.of(ref));
    }

    private static ClaimSubjectResolver.Resolved resolve(GraphSnapshot g, String ref, String kind) {
        return new ClaimSubjectResolver(g).resolve(ClaimReference.of(ref, kind));
    }
}
