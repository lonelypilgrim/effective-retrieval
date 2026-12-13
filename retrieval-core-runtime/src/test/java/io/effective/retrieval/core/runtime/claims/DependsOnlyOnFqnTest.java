package io.effective.retrieval.core.runtime.claims;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T035 / FR-021, RC-005.1, SC-002) — <strong>the merge gate.</strong>
 *
 * <p>Feature 215's {@code dependsOnlyOn} compared each dependency token <em>as written</em> against
 * the allowed package prefix. Java source writes supertypes and interfaces by SIMPLE name whenever
 * they are in scope, so {@code HibernateVisitDAO implements VisitDAO} yields the token
 * {@code "VisitDAO"} — which does not start with {@code "org.openmrs"} — and the engine refuted a
 * claim that is true. The measured gate found this on real corpus shape, and the spec made fixing it
 * the blocking precondition for shipping the surface: a verifier that over-refutes is worse than no
 * verifier, because its false negatives are the ones a caller will act on.
 *
 * <p><strong>The rule this pins is keyed on the token, not on the graph.</strong>
 * <ul>
 *   <li>A <em>package-qualified</em> token (lower-case first segment) IS its own answer —
 *       {@code java.util.List} is outside {@code org.openmrs} and no lookup can change that.
 *       Resolution is not attempted, and the output stays byte-identical to 215 (FR-022). A
 *       <em>nested-type-shaped</em> token ({@code Outer.Inner}) IS resolved; that is a declared
 *       change from 215.</li>
 *   <li>A <em>simple-name</em> token carries no package, so it is resolved against the graph and the
 *       resolved FQN is compared. This mirrors {@code TypeResolver}'s own rule in the java-source
 *       plugin: a qualified name that misses is genuinely external; a simple name gets looked up.</li>
 *   <li>A simple name that resolves to nothing, or to candidates that DISAGREE, is
 *       {@code NOT_REPRESENTABLE} — never {@code REFUTED}. Refuting on an unknown package is the same
 *       defect in a new costume.</li>
 * </ul>
 *
 * <p><strong>A definite refutation outranks an undecidable token.</strong> Feature 215 short-circuited
 * on the first offending token in sorted order; that is now wrong, because an undecidable token
 * sorting earlier would mask a token that is definitely outside. The scan completes and REFUTED wins.
 */
class DependsOnlyOnFqnTest {

    private static final String ALLOWED = "org.openmrs";
    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    // ===== the defect the gate blocked on =====

    @Test
    void aSimpleNamedSupertypeInsideTheAllowedPackageIsConfirmed() {
        // HibernateVisitDAO implements VisitDAO; the real type is org.openmrs.api.db.VisitDAO, which is
        // inside org.openmrs. Feature 215 answered REFUTED. The claim is true.
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of("VisitDAO"), List.of()),
                type("java.interface:dao", "VisitDAO", "org.openmrs.api.db.VisitDAO"));

        ClaimResult r = evaluate(g, "java.class:impl");
        assertThat(r.verdict())
                .describedAs("FR-021: resolve the token, compare FQNs — the simple name is not the answer")
                .isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(r.witnesses()).contains("VisitDAO");
    }

    @Test
    void aSimpleNamedSupertypeOutsideTheAllowedPackageIsStillRefuted() {
        // The control that keeps the fix from being a blanket amnesty: resolution can just as easily
        // confirm a violation, and then the witness is the RESOLVED FQN — the thing actually outside.
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of("HttpServlet"), List.of()),
                type("java.class:servlet", "HttpServlet", "javax.servlet.http.HttpServlet"));

        ClaimResult r = evaluate(g, "java.class:impl");
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(r.witnesses())
                .describedAs("the resolved FQN is what is outside the package; the simple name alone "
                        + "would leave the caller to look it up again")
                .contains("javax.servlet.http.HttpServlet");
        assertThat(r.reason()).contains("javax.servlet.http.HttpServlet").contains(ALLOWED);
    }

    // ===== undecidable is never a refutation =====

    @Test
    void aSimpleNameThatResolvesToNothingIsNotRepresentable() {
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of("SomeExternalThing"), List.of()));

        ClaimResult r = evaluate(g, "java.class:impl");
        assertThat(r.verdict())
                .describedAs("its package is unknown, so neither answer is supported by evidence")
                .isEqualTo(ClaimVerdict.NOT_REPRESENTABLE);
        assertThat(r.reason()).contains("SomeExternalThing");
    }

    @Test
    void aSimpleNameWhoseCandidatesDisagreeIsNotRepresentable() {
        // Two project types share the simple name; one is inside the allowed package and one is not.
        // Picking either would be a guess dressed as a verdict.
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of("Helper"), List.of()),
                type("java.class:h1", "Helper", "org.openmrs.util.Helper"),
                type("java.class:h2", "Helper", "com.other.Helper"));

        ClaimResult r = evaluate(g, "java.class:impl");
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_REPRESENTABLE);
        assertThat(r.reason()).contains("Helper");
    }

    @Test
    void aSimpleNameWhoseCandidatesAllAgreeIsDecided() {
        // Ambiguity only blocks a verdict when it CHANGES the verdict. Two candidates, both inside the
        // allowed package: which one it is does not matter to this claim.
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of("Helper"), List.of()),
                type("java.class:h1", "Helper", "org.openmrs.util.Helper"),
                type("java.class:h2", "Helper", "org.openmrs.api.Helper"));

        assertThat(evaluate(g, "java.class:impl").verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
    }

    // ===== qualified tokens are unchanged (FR-022 byte-identity) =====

    @Test
    void aQualifiedTokenOutsideTheAllowedPackageIsRefutedWithoutAnyLookup() {
        // java.util.List is its own answer. Resolving it would find nothing and would turn a correct
        // refutation into NOT_REPRESENTABLE -- which would make the predicate useless on real code,
        // where most dependencies are JDK types.
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of(), List.of("java.util.List")));

        ClaimResult r = evaluate(g, "java.class:impl");
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(r.witnesses()).containsExactly("java.util.List");
        assertThat(r.reason())
                .describedAs("FR-022: the qualified-token path is byte-identical to feature 215")
                .isEqualTo("depends on 'java.util.List' which is outside the allowed 'org.openmrs'");
    }

    @Test
    void aQualifiedTokenInsideTheAllowedPackageIsConfirmed() {
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "org.openmrs.BaseOpenmrsObject", List.of(), List.of("org.openmrs.Visit")));
        assertThat(evaluate(g, "java.class:impl").verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
    }

    // ===== precedence =====

    @Test
    void aDefiniteRefutationOutranksAnUndecidableTokenRegardlessOfOrder() {
        // 'AAAUnknown' sorts first and is undecidable; 'java.util.List' is definitely outside. Feature
        // 215 short-circuited on the first offending token, so a scan that still stops early would
        // answer NOT_REPRESENTABLE and hide a real violation.
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of("AAAUnknown"), List.of("java.util.List")));

        ClaimResult r = evaluate(g, "java.class:impl");
        assertThat(r.verdict())
                .describedAs("REFUTED is the stronger, evidence-backed answer and must win")
                .isEqualTo(ClaimVerdict.REFUTED);
        assertThat(r.witnesses()).contains("java.util.List");
    }

    @Test
    void theFirstOffendingTokenInSortedOrderIsStillTheDeterministicWitness() {
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of(), List.of("zz.Last", "aa.First")));

        ClaimResult r = evaluate(g, "java.class:impl");
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(r.witnesses())
                .describedAs("FR-025: sorted scan, so the same graph always names the same witness")
                .containsExactly("aa.First");
    }

    @Test
    void anArtifactWithNoDependenciesAtAllIsConfirmedNotVacuouslySoSincetheSubjectExists() {
        GraphSnapshot g = graph(subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                "", List.of(), List.of()));
        ClaimResult r = evaluate(g, "java.class:impl");
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(r.reason()).contains("0 dependencies");
    }

    // ===== fixtures =====

    private ClaimResult evaluate(GraphSnapshot g, String subjectId) {
        FactClaim claim = new FactClaim(ClaimPredicate.DEPENDS_ONLY_ON,
                ClaimReference.of(subjectId), null, null, List.of(), null, ALLOWED, null);
        return evaluator.evaluateInherited(g, null, claim, subjectId);
    }

    private static GraphSnapshot graph(Artifact... artifacts) {
        return new GraphSnapshotStore().build("g", "g", List.of(artifacts), List.of());
    }

    private static Artifact subject(String id, String qn, String superclass, List<String> interfaces,
                                    List<String> imports) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("superclass", superclass);
        fields.put("interfaces", new ArrayList<>(interfaces));
        fields.put("imports", Map.of("normal", new ArrayList<>(imports)));
        return artifact(id, "java.class", simpleNameOf(qn), qn, fields);
    }

    private static Artifact type(String id, String simpleName, String qn) {
        return artifact(id, id.startsWith("java.interface") ? "java.interface" : "java.class",
                simpleName, qn, Map.of());
    }

    private static Artifact artifact(String id, String kind, String name, String qn,
                                     Map<String, Object> fields) {
        return new Artifact(id, kind, "api", name, qn, name, name, "api/" + name + ".java:1", fields,
                "test", "g", List.of(new Evidence("test", "api/" + name + ".java", 1, 1, "src",
                "fixture", Confidence.EXACT)));
    }

    private static String simpleNameOf(String qn) {
        int dot = qn.lastIndexOf('.');
        return dot < 0 ? qn : qn.substring(dot + 1);
    }

    // ===== FR-021's defect, found again in lives-in-layer by the T040 replay =====

    @Test
    void aPackageShapedLayerValueMatchesTheSubjectsPackage() {
        // T040 found this: `HibernateVisitDAO lives in the dao layer (org.openmrs.api.db.hibernate)`
        // came back REFUTED. The class really IS in that package. livesInLayer compared the written
        // value against MODULE and architectural ROLE only, so a package-shaped value matched nothing
        // and the engine asserted the claim was FALSE -- the same shape mismatch FR-021 fixed for
        // dependsOnlyOn, and the same wrong conclusion: an unmatched value of a DIFFERENT SHAPE is
        // not evidence of falsity.
        GraphSnapshot g = graph(withRole("java.class:dao", "org.openmrs.api.db.hibernate.HibernateVisitDAO",
                "role.repository"));
        assertThat(livesInLayer(g, "java.class:dao", "org.openmrs.api.db.hibernate").verdict())
                .isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(livesInLayer(g, "java.class:dao", "org.openmrs.api.db").verdict())
                .describedAs("a package PREFIX is a layer too — 'lives in org.openmrs.api.db' is true "
                        + "of everything beneath it")
                .isEqualTo(ClaimVerdict.CONFIRMED);
    }

    @Test
    void aPackageThatGenuinelyDoesNotContainTheSubjectIsStillRefuted() {
        GraphSnapshot g = graph(withRole("java.class:dao", "org.openmrs.api.db.hibernate.HibernateVisitDAO",
                "role.repository"));
        assertThat(livesInLayer(g, "java.class:dao", "org.openmrs.web").verdict())
                .describedAs("the package is a positive witness that CONTRADICTS the claim")
                .isEqualTo(ClaimVerdict.REFUTED);
    }

    @Test
    void moduleAndRoleMatchingAreUnchangedByThePackageRung() {
        // FR-022: the inherited semantics keep working, and the module/role rungs are still checked
        // FIRST -- the package rung is additive, not a replacement.
        GraphSnapshot g = graph(withRole("java.class:svc", "app.api.Svc", "role.service"));
        assertThat(livesInLayer(g, "java.class:svc", "api").verdict())
                .describedAs("module match, exactly as feature 215 did it")
                .isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(livesInLayer(g, "java.class:svc", "service").verdict())
                .describedAs("architectural-role match, exactly as feature 215 did it")
                .isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(livesInLayer(g, "java.class:svc", "web").verdict())
                .describedAs("matches no module, no role and no package prefix")
                .isEqualTo(ClaimVerdict.REFUTED);
    }

    private ClaimResult livesInLayer(GraphSnapshot g, String subjectId, String layer) {
        FactClaim claim = new FactClaim(ClaimPredicate.LIVES_IN_LAYER, ClaimReference.of(subjectId),
                null, null, List.of(), null, layer, null);
        return evaluator.evaluateInherited(g, null, claim, subjectId);
    }

    private static Artifact withRole(String id, String qn, String role) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("architecturalRole", role);
        return artifact(id, "java.class", simpleNameOf(qn), qn, fields);
    }

    // ===== found by the final review, all executed against the shipped code =====

    @Test
    void aGenericTypeArgumentIsNotTheDependency() {
        // Tokens keep their generic arguments verbatim, so `VisitDAO<org.openmrs.Visit>` reached the
        // comparison whole and was refuted on the raw string -- a false REFUTED about a raw type and
        // an argument that are BOTH inside the allowed package.
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of("VisitDAO<org.openmrs.Visit>"), List.of()),
                type("java.interface:dao", "VisitDAO", "org.openmrs.api.db.VisitDAO"));
        assertThat(evaluate(g, "java.class:impl").verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
    }

    @Test
    void aNestedTypeReferenceIsResolvedRatherThanAssumedQualified() {
        // `Outer.Inner` is dotted but NOT qualified. Treating every dotted token as its own answer
        // refuted a nested type whose real FQN is inside the allowed package.
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of("VisitDAO.Callback"), List.of()),
                type("java.interface:cb", "Callback", "org.openmrs.api.db.VisitDAO.Callback"));
        assertThat(evaluate(g, "java.class:impl").verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
    }

    @Test
    void aDottedTokenTheGraphDoesNotKnowIsStillItsOwnAnswer() {
        // The control: resolving dotted tokens must not turn correct refutations into
        // NOT_REPRESENTABLE, which would make the predicate useless where most deps are JDK types.
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of(), List.of("java.util.List")));
        ClaimResult r = evaluate(g, "java.class:impl");
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(r.witnesses()).containsExactly("java.util.List");
    }

    @Test
    void aDependencyTokenIsOnlyAnsweredByATypeNeverByAFieldOrMethod() {
        // The resolver indexes EVERY kind by name, so the token `Logger` -- the absent
        // org.slf4j.Logger -- matched a FIELD named `logger` and produced a FALSE CONFIRMED: a
        // third-party dependency reported as inside the allowed package. A dependency token names a
        // TYPE; nothing else can answer for it.
        Artifact field = artifact("java.field:log", "java.field", "logger",
                "org.openmrs.other.Thing#logger", Map.of());
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of(), List.of("Logger")),
                field);
        ClaimResult r = evaluate(g, "java.class:impl");
        assertThat(r.verdict())
                .describedAs("the package of org.slf4j.Logger is unknown to this index, so neither "
                        + "answer is supported by evidence")
                .isEqualTo(ClaimVerdict.NOT_REPRESENTABLE);
    }

    @Test
    void aTypeCandidateStillDecidesEvenWhenAMemberSharesItsName() {
        // The complement: filtering to types must not discard a genuine type answer just because a
        // same-named member exists.
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of(), List.of("Helper")),
                artifact("java.field:h", "java.field", "Helper", "org.openmrs.X#Helper", Map.of()),
                type("java.class:helper", "Helper", "org.openmrs.util.Helper"));
        assertThat(evaluate(g, "java.class:impl").verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
    }

    // ===== regression: the type-kind narrowing must not silence a TRUE refutation =====

    @Test
    void aCallsEdgeToAnOutsideMethodStillRefutes() {
        // Found by the fold re-review. dependsOnlyOn branch (a) adds the qualifiedName of each
        // `calls` TARGET, and calls edges target METHODS -- `org.hibernate.Session#save(Object)`. The
        // type-kind narrowing sent that through the resolver, matched a java.method, rejected it as
        // not-a-type and answered NOT_REPRESENTABLE where the honest answer is REFUTED.
        //
        // For a METHOD subject this was total: methods carry no superclass/interfaces/imports fields,
        // so calls edges are the ONLY dependency source -- depends-only-on on a method could
        // essentially never refute. And a method subject is this feature's own documented input shape.
        Artifact caller = artifact("java.method:caller", "java.method", "load",
                "org.openmrs.api.db.HibernateVisitDAO#load()", Map.of());
        Artifact callee = artifact("java.method:callee", "java.method", "save",
                "org.hibernate.Session#save(Object)", Map.of());
        GraphSnapshot g = new GraphSnapshotStore().build("g", "g", List.of(caller, callee),
                List.of(new Link("l", "java.method:caller", "java.method:callee", "calls",
                        Confidence.EXACT, "calls", Map.of(), "test", "g",
                        List.of(new Evidence("test", "x.java", 1, 1, "", "f", Confidence.EXACT)))));

        ClaimResult r = evaluate(g, "java.method:caller");
        assertThat(r.verdict())
                .describedAs("the callee's FQN is unambiguous and present; the graph CAN decide this")
                .isEqualTo(ClaimVerdict.REFUTED);
        assertThat(r.witnesses()).containsExactly("org.hibernate.Session#save(Object)");
    }

    @Test
    void aStaticMemberImportStillRefutes() {
        // The same defect via branch (b): importMap() emits static entries like
        // `org.openmrs.util.OpenmrsConstants.PERSON_TYPE`, which the member-form rung resolves to a
        // java.field -- again not a type, again silenced.
        Artifact field = artifact("java.field:pt", "java.field", "PERSON_TYPE",
                "org.openmrs.util.OpenmrsConstants#PERSON_TYPE", Map.of());
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of(), List.of("org.openmrs.util.OpenmrsConstants.PERSON_TYPE")),
                field);
        ClaimResult r = evaluator.evaluateInherited(g, null,
                new FactClaim(ClaimPredicate.DEPENDS_ONLY_ON, ClaimReference.of("java.class:impl"),
                        null, null, List.of(), null, "org.openmrs.api", null), "java.class:impl");
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.REFUTED);
    }

    @Test
    void aPackageQualifiedTokenIsNeverResolvedWhileANestedNameStillIs() {
        // The rule that fixes both, stated once: by Java convention a PACKAGE-qualified name starts
        // lowercase and is its own answer, while `Outer.Inner` starts uppercase and gets looked up.
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of("VisitDAO.Callback"), List.of("java.util.List")),
                type("java.interface:cb", "Callback", "org.openmrs.api.db.VisitDAO.Callback"));
        ClaimResult r = evaluate(g, "java.class:impl");
        assertThat(r.verdict())
                .describedAs("java.util.List is lowercase-rooted so it stays its own answer and refutes; "
                        + "VisitDAO.Callback is resolved and is inside")
                .isEqualTo(ClaimVerdict.REFUTED);
        assertThat(r.witnesses()).containsExactly("java.util.List");
    }

    @Test
    void aGenericInAMethodParameterListIsNotTruncatedAway() {
        // eraseGenerics cut at the FIRST '<' in the whole token, so a callee QN carrying a generic
        // parameter became `org.hibernate.Session#save(java.util.List` -- mangling a member QN into
        // something that is neither a type nor a valid identifier.
        Artifact caller = artifact("java.method:caller", "java.method", "load",
                "org.openmrs.api.db.HibernateVisitDAO#load()", Map.of());
        Artifact callee = artifact("java.method:callee", "java.method", "save",
                "org.hibernate.Session#save(java.util.List<Visit>)", Map.of());
        GraphSnapshot g = new GraphSnapshotStore().build("g", "g", List.of(caller, callee),
                List.of(new Link("l", "java.method:caller", "java.method:callee", "calls",
                        Confidence.EXACT, "calls", Map.of(), "test", "g",
                        List.of(new Evidence("test", "x.java", 1, 1, "", "f", Confidence.EXACT)))));

        ClaimResult r = evaluate(g, "java.method:caller");
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(r.witnesses())
                .describedAs("the witness is the callee as written, not a truncated fragment")
                .containsExactly("org.hibernate.Session#save(java.util.List<Visit>)");
    }

    @Test
    void anUnresolvableNestedTypeNameIsUndecidableNotOutside() {
        // A package-qualified token carries its package, so it answers itself. A NESTED-type-shaped
        // token does not: `Outer.Inner` says nothing about which package Outer lives in. Falling back
        // to OUTSIDE for it asserts "outside the allowed package" on no evidence -- FR-021's own
        // principle ("an unmatched value of a different shape is not evidence of falsity") violated in
        // the very shape the dotted rule was written for. If the real type is org.openmrs.Outer.Inner,
        // the claim is TRUE and we refuted it.
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of("Outer.Inner"), List.of()));
        ClaimResult r = evaluate(g, "java.class:impl");
        assertThat(r.verdict())
                .describedAs("its package is unknown, exactly as for an unresolvable SIMPLE name")
                .isEqualTo(ClaimVerdict.NOT_REPRESENTABLE);
        assertThat(r.reason()).contains("Outer.Inner");
    }

    @Test
    void anUnresolvableNestedNameDoesNotWeakenThePackageQualifiedCase() {
        // The control: the two shapes must stay distinguishable. A lower-case-rooted token is still
        // its own answer and still refutes, because it DOES carry its package.
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of("Outer.Inner"), List.of("com.vendor.Thing")));
        ClaimResult r = evaluate(g, "java.class:impl");
        assertThat(r.verdict())
                .describedAs("a definite refutation still outranks the undecidable token")
                .isEqualTo(ClaimVerdict.REFUTED);
        assertThat(r.witnesses()).containsExactly("com.vendor.Thing");
    }

    @Test
    void aDottedNameWhoseCandidatesDisagreeIsUndecidableJustLikeASimpleOne() {
        // Coverage gap named by the third review. The disagree rule was pinned only for SIMPLE names
        // (aSimpleNameWhoseCandidatesDisagreeIsNotRepresentable), so an over-broad
        // `UNDECIDABLE -> OUTSIDE` fallback on the dotted path could collapse "candidates disagree"
        // into a decisive REFUTED with a reason the graph does not support -- and no test would say so.
        // The fallback is gone; this pins that it stays gone, on the dotted path too.
        GraphSnapshot g = graph(
                subject("java.class:impl", "org.openmrs.api.db.HibernateVisitDAO",
                        "", List.of("VisitDAO.Callback"), List.of()),
                type("java.interface:in", "Callback", "org.openmrs.api.db.VisitDAO.Callback"),
                type("java.interface:out", "Callback", "com.other.VisitDAO.Callback"));

        ClaimResult r = evaluate(g, "java.class:impl");
        assertThat(r.verdict())
                .describedAs("one candidate is inside and one is outside; picking either would be a "
                        + "guess dressed as a verdict")
                .isEqualTo(ClaimVerdict.NOT_REPRESENTABLE);
        assertThat(r.reason()).contains("VisitDAO.Callback");
    }
}
