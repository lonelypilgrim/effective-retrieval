package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.index.lucene.NearMissCandidate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 521 (FR-001..FR-005, TQ-001): a member name with a written owner that matches nothing lists the owner's
 * member first. The lists are pinned through the real classify, {@code MemberBranch}, simple-name and kind path of
 * {@link ResolveSymbolService}, with the Java structural projection so members carry {@code containingType}. A
 * recording subclass shows which near-miss read ran, so "unchanged" for every other form is proven by the call.
 */
class ResolveMemberNearMissTest {

    private static final String OUTER = "java.class:com.acme.ledger.Outer";
    private static final String OUTER_BUILD = "java.method:com.acme.ledger.Outer#build()";
    private static final String OUTER_BUILD_INT = "java.method:com.acme.ledger.Outer#build(int)";
    private static final String A_BUILD = "java.method:a.A#build()";
    private static final String B_BUILDER = "java.method:a.B#builder()";
    private static final String OTHER_BUILDX = "java.method:com.other.Outer#buildX()";

    private static List<Artifact> buildFixture() {
        return new ArrayList<>(List.of(
                type(OUTER, "Outer", "com.acme.ledger.Outer"),
                member(OUTER_BUILD, "java.method", "build", "com.acme.ledger.Outer"),
                member(A_BUILD, "java.method", "build", "a.A"),
                member(B_BUILDER, "java.method", "builder", "a.B"),
                member(OTHER_BUILDX, "java.method", "buildX", "com.other.Outer")));
    }

    // --- US1-1..6 through the service ------------------------------------------------------------------------------

    @Test
    void aMemberTypoUnderTheFullOwnerListsTheOwnersMemberFirst() {
        Recording lucene = recording(buildFixture());

        ResolveSymbolOutcome outcome = resolve(lucene, "com.acme.ledger.Outer#buildr", null);

        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(codes(outcome)).contains(ResolveDiagnosticCodes.NO_MATCH);
        assertThat(ids(outcome)).containsExactly(OUTER_BUILD, OTHER_BUILDX, A_BUILD, B_BUILDER);
        assertThat(lucene.calls).containsExactly("M:buildr|null|5|com.acme.ledger.Outer");
        assertThat(lucene.resolveSymbolNearMisses("buildr", null, 5).getFirst().artifactId())
                .as("317 on the same index puts a decoy first")
                .isEqualTo(A_BUILD);
    }

    @Test
    void aShortOwnerListsTheOwnersMemberFirst() {
        assertThat(ids(resolve(recording(buildFixture()), "Outer#buildr", null)))
                .containsExactly(OUTER_BUILD, OTHER_BUILDX, A_BUILD, B_BUILDER);
    }

    @Test
    void aWrongOwnerPackageListsTheOwnersMemberFirst() {
        ResolveSymbolOutcome outcome = resolve(recording(buildFixture()), "com.acme.zz.Outer#build", null);

        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(ids(outcome)).containsExactly(OUTER_BUILD, A_BUILD, OTHER_BUILDX, B_BUILDER);
    }

    @Test
    void anOwnersMemberBehindTwoHundredSameNameMembersLeads() {
        String panelLink = "java.method:com.acme.view.Panel#link()";
        List<Artifact> artifacts = new ArrayList<>(sameNameMethods("link", 205));
        artifacts.add(member(panelLink, "java.method", "link", "com.acme.view.Panel"));

        assertThat(ids(resolve(recording(artifacts), "com.acme.zz.Panel#link", null)).getFirst()).isEqualTo(panelLink);
    }

    @Test
    void aDottedLowercaseTailUnderAWrongOwnerPackageListsTheField() {
        String ledgerTotal = "java.field:com.acme.ledger.Outer#total";
        String aTotal = "java.field:a.A#total";
        Recording lucene = recording(List.of(
                member(ledgerTotal, "java.field", "total", "com.acme.ledger.Outer"),
                member(aTotal, "java.field", "total", "a.A")));

        ResolveSymbolOutcome outcome = resolve(lucene, "com.acme.zz.Outer.total", null);

        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(ids(outcome)).containsExactly(ledgerTotal, aTotal);
        assertThat(lucene.calls).containsExactly("M:total|null|5|com.acme.zz.Outer");
    }

    @Test
    void aSignatureThatMatchesNoOverloadListsTheOwnersOverloadsFirst() {
        List<Artifact> artifacts = buildFixture();
        artifacts.add(member(OUTER_BUILD_INT, "java.method", "build", "com.acme.ledger.Outer"));
        Recording lucene = recording(artifacts);

        ResolveSymbolOutcome outcome = resolve(lucene, "com.acme.ledger.Outer#build(long)", null);

        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(ids(outcome)).containsExactly(OUTER_BUILD, OUTER_BUILD_INT, A_BUILD, OTHER_BUILDX, B_BUILDER);
        assertThat(lucene.calls).containsExactly("M:build|null|5|com.acme.ledger.Outer");
    }

    @Test
    void aNestedOwnerCreditsBothOfItsSegments() {
        String nested = "java.method:com.acme.Outer.Inner#build()";
        String decoy = "java.method:a.Inner#build()";
        Recording lucene = recording(List.of(
                member(nested, "java.method", "build", "com.acme.Outer.Inner"),
                member(decoy, "java.method", "build", "a.Inner")));

        assertThat(ids(resolve(lucene, "Outer.Inner#buildr", null))).containsExactly(nested, decoy);
        assertThat(ids(resolve(lucene, "#buildr", null)))
                .as("317 (no owner) puts the decoy first by id")
                .containsExactly(decoy, nested);
    }

    @Test
    void theWrittenOwnerComparesCaseInsensitively() {
        Recording lucene = recording(buildFixture());

        assertThat(ids(resolve(lucene, "com.ACME.ledger.outer#buildr", null)))
                .containsExactly(OUTER_BUILD, OTHER_BUILDX, A_BUILD, B_BUILDER);
    }

    // --- which read runs -------------------------------------------------------------------------------------------

    @Test
    void everyMemberFormWithAnOwnerTakesTheMemberReadWithTheWrittenOwner() {
        Recording lucene = recording(buildFixture());
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("Outer#buildr", "M:buildr|null|5|Outer");
        expected.put("com.acme.zz.Outer#buildr", "M:buildr|null|5|com.acme.zz.Outer");
        expected.put("com.acme.zz.Outer.buildr", "M:buildr|null|5|com.acme.zz.Outer");
        expected.put("com.acme.ledger.Outer#build(long)", "M:build|null|5|com.acme.ledger.Outer");

        expected.forEach((name, call) -> {
            lucene.calls.clear();
            assertThat(resolve(lucene, name, null).variant()).as(name).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
            assertThat(lucene.calls).as(name).containsExactly(call);
        });
    }

    @Test
    void everyOtherFormKeepsItsOwnRead() {
        Recording lucene = recording(buildFixture());
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("Buildr", "3:Buildr|null|5");
        expected.put("buildr", "3:buildr|null|5");
        expected.put("#buildr", "3:buildr|null|5");
        expected.put("com.acme.zz.Outer.Buildr", "4:Buildr|null|5|com.acme.zz.Outer.Buildr");
        // Ambiguous dotted forms put TYPE first (CONSTANT_CASE needs an underscore), so they keep 520's read even
        // though their second interpretation is a MEMBER with an owner.
        expected.put("com.acme.zz.Outer.BUILDER_KEY", "4:BUILDER_KEY|null|5|com.acme.zz.Outer.BUILDER_KEY");
        expected.put("com.acme.zz.Outer._Builder", "4:_Builder|null|5|com.acme.zz.Outer._Builder");

        expected.forEach((name, call) -> {
            lucene.calls.clear();
            assertThat(resolve(lucene, name, null).variant()).as(name).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
            assertThat(lucene.calls).as(name).containsExactly(call);
        });
        assertThat(SymbolNameForm.classify("com.acme.zz.Outer.BUILDER_KEY")).hasSize(2);
        assertThat(SymbolNameForm.classify("com.acme.zz.Outer._Builder")).hasSize(2);
    }

    @Test
    void aMemberNameThatResolvesCarriesNoNearMissesAndScansNone() {
        Recording lucene = recording(buildFixture());

        ResolveSymbolOutcome outcome = resolve(lucene, "com.acme.ledger.Outer#build", null);

        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(outcome.nearMisses()).isEmpty();
        assertThat(lucene.calls).isEmpty();
    }

    @Test
    void onlyARecognisedKindNarrowsTheMemberRead() {
        Recording lucene = recording(buildFixture());

        resolve(lucene, "com.acme.zz.Outer#build", "java.method");
        assertThat(lucene.calls).containsExactly("M:build|java.method|5|com.acme.zz.Outer");

        lucene.calls.clear();
        ResolveSymbolOutcome unrecognised = resolve(lucene, "com.acme.zz.Outer#build", "java.nonsense");
        assertThat(codes(unrecognised)).contains(ResolveDiagnosticCodes.INVALID_KIND);
        assertThat(lucene.calls).containsExactly("M:build|null|5|com.acme.zz.Outer");
        assertThat(ids(unrecognised).getFirst()).isEqualTo(OUTER_BUILD);
    }

    @Test
    void anOwnerlessMemberKeeps317sCutPastTwoHundredSameNameRows() {
        // "#link(long)" is a MEMBER with a signature and no owner: the signature filter leaves nothing, so it ends none.
        // 205 link() methods, then a field LINK indexed last whose id sorts before every method's: if the member read
        // reached an ownerless name, its same-name read would surface the field first.
        List<Artifact> artifacts = new ArrayList<>(sameNameMethods("link", 205));
        String field = "java.field:a.A#LINK";
        artifacts.add(member(field, "java.field", "LINK", "a.A"));
        Recording lucene = recording(artifacts);

        ResolveSymbolOutcome outcome = resolve(lucene, "#link(long)", null);

        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(ids(outcome)).hasSize(5).doesNotContain(field);
        assertThat(lucene.calls).containsExactly("3:link|null|5");

        // Positive control on the same index: with an owner, the member read's same-name read reaches the field, and
        // its owner a.A shares the written owner's last segment, so it leads.
        lucene.calls.clear();
        ResolveSymbolOutcome owned = resolve(lucene, "com.acme.zz.A#link(long)", null);
        assertThat(owned.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(ids(owned).getFirst()).isEqualTo(field);
        assertThat(lucene.calls).containsExactly("M:link|null|5|com.acme.zz.A");
    }

    @Test
    void memberOwnerIsTheTypePartOfAMemberInterpretationOnly() {
        assertThat(ResolveSymbolService.memberOwner(SymbolNameForm.classify("Outer#build").getFirst()))
                .isEqualTo("Outer");
        assertThat(ResolveSymbolService.memberOwner(SymbolNameForm.classify("com.acme.Outer.build").getFirst()))
                .isEqualTo("com.acme.Outer");
        assertThat(ResolveSymbolService.memberOwner(SymbolNameForm.classify("build").getFirst())).isNull();
        assertThat(ResolveSymbolService.memberOwner(SymbolNameForm.classify("#build(long)").getFirst())).isNull();
        assertThat(ResolveSymbolService.memberOwner(SymbolNameForm.classify("com.acme.Outer.Builder").getFirst()))
                .isNull();
        assertThat(ResolveSymbolService.memberOwner(
                new SymbolNameForm.Interpretation(SymbolNameForm.FormKind.MEMBER, "build", null, "  "))).isNull();
        assertThat(ResolveSymbolService.memberOwner(
                new SymbolNameForm.Interpretation(SymbolNameForm.FormKind.TYPE, "Builder", "a.Builder", "a")))
                .as("a TYPE interpretation never takes the member read, whatever it carries")
                .isNull();
    }

    // --- fixtures --------------------------------------------------------------------------------------------------

    /** Records each near-miss read: "3:simple|kind|cap", "4:…|dotted" (520) or "M:…|owner" (521). */
    private static final class Recording extends LuceneArtifactSearch {
        private final List<String> calls = new ArrayList<>();
        private int nested;

        @Override
        public synchronized List<NearMissCandidate> resolveSymbolNearMisses(
                String simpleName, String kindHintOrNull, int returnCap) {
            if (nested == 0) {
                calls.add("3:" + simpleName + "|" + kindHintOrNull + "|" + returnCap);
            }
            return super.resolveSymbolNearMisses(simpleName, kindHintOrNull, returnCap);
        }

        @Override
        public synchronized List<NearMissCandidate> resolveSymbolNearMisses(
                String simpleName, String kindHintOrNull, int returnCap, String dottedQualifiedNameOrNull) {
            calls.add("4:" + simpleName + "|" + kindHintOrNull + "|" + returnCap + "|" + dottedQualifiedNameOrNull);
            nested++;
            try {
                return super.resolveSymbolNearMisses(simpleName, kindHintOrNull, returnCap, dottedQualifiedNameOrNull);
            } finally {
                nested--;
            }
        }

        @Override
        public synchronized List<NearMissCandidate> resolveSymbolMemberNearMisses(
                String simpleName, String kindHintOrNull, int returnCap, String writtenOwnerOrNull) {
            calls.add("M:" + simpleName + "|" + kindHintOrNull + "|" + returnCap + "|" + writtenOwnerOrNull);
            nested++;
            try {
                return super.resolveSymbolMemberNearMisses(simpleName, kindHintOrNull, returnCap, writtenOwnerOrNull);
            } finally {
                nested--;
            }
        }
    }

    private static Recording recording(List<Artifact> artifacts) {
        Recording lucene = new Recording();
        Map<String, List<StructuralAttribute>> projection = new LinkedHashMap<>();
        for (String kind : List.of("java.method", "java.field", "java.constructor")) {
            projection.put(kind, List.of(new StructuralAttribute(kind, "containingType", Cardinality.SINGLE,
                    MatchStyle.EXACT, Confidence.EXACT)));
        }
        lucene.setStructuralAttributeProjection(projection);
        lucene.index(artifacts, "gen-1");
        return lucene;
    }

    private static ResolveSymbolOutcome resolve(LuceneArtifactSearch lucene, String name, String kind) {
        return new ResolveSymbolService(lucene).resolve(new ResolveSymbolRequest(name, kind, null), "gen-1",
                GenerationFreshnessState.CURRENT, false);
    }

    private static List<String> ids(ResolveSymbolOutcome outcome) {
        return outcome.nearMisses().stream().map(NearMissCandidate::artifactId).toList();
    }

    private static List<String> codes(ResolveSymbolOutcome outcome) {
        return outcome.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static List<Artifact> sameNameMethods(String name, int count) {
        List<Artifact> methods = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String owner = String.format("a.M%03d", i);
            methods.add(member("java.method:" + owner + "#" + name + "()", "java.method", name, owner));
        }
        return methods;
    }

    /** A member: its qualified name is its id without the kind prefix, and it carries {@code containingType}. */
    private static Artifact member(String id, String kind, String name, String owner) {
        String qn = id.substring(id.indexOf(':') + 1);
        Evidence evidence = new Evidence("p", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qn, "s", "t", "F.java:L1", Map.of("containingType", owner), "p",
                "gen-1", List.of(evidence));
    }

    private static Artifact type(String id, String name, String qn) {
        Evidence evidence = new Evidence("p", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, "java.class", "root", name, qn, "s", "t", "F.java:L1", Map.of(), "p", "gen-1",
                List.of(evidence));
    }
}
