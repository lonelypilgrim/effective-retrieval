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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 520 (FR-001, FR-005): only a dotted TYPE request takes the overlap-ordered near-miss read; every other
 * request takes 317's read, unchanged. A recording subclass shows which read ran and with what, so "unchanged" is
 * proven by the call, not inferred from a list that might happen to match.
 */
class ResolveDottedNearMissTest {

    private static final String RECORD = "java.record:com.acme.ledger.Outer.Builder";

    /** The record, plus six same-name decoys that sort before it under 317's (distance, name, id) order. */
    private static List<Artifact> builderFixture() {
        return List.of(
                artifact(RECORD, "java.record", "Builder", "com.acme.ledger.Outer.Builder"),
                artifact("java.class:a.x.Builder", "java.class", "Builder", "a.x.Builder"),
                artifact("java.class:org.other.Builder", "java.class", "Builder", "org.other.Builder"),
                member("java.constructor:com.acme.ledger.Outer.Builder#<init>()", "java.constructor", "Builder",
                        "com.acme.ledger.Outer.Builder#<init>()", "com.acme.ledger.Outer.Builder"),
                artifact("doc.section:docs/guide.md#builder", "doc.section", "builder", "docs/guide.md#builder"),
                member("java.field:a.Config#BUILDER", "java.field", "BUILDER", "a.Config#BUILDER", "a.Config"),
                member("java.method:a.Factory#builder()", "java.method", "builder", "a.Factory#builder()", "a.Factory"));
    }

    @Test
    void aWrongPackageTypeNameTakesTheDottedReadAndListsTheRecordFirst() {
        Recording lucene = recording(builderFixture());

        ResolveSymbolOutcome outcome = resolve(lucene, "com.acme.zz514.Outer.Builder", null);

        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(codes(outcome)).contains(ResolveDiagnosticCodes.NO_MATCH);
        assertThat(outcome.nearMisses().getFirst()).isEqualTo(new NearMissCandidate("Builder", 0, RECORD));
        assertThat(lucene.calls).containsExactly("4:Builder|null|5|com.acme.zz514.Outer.Builder");
    }

    @Test
    void everyOwnerlessRequestTakes317sReadUnchanged() {
        // 521 (D5): member names with an owner (Outer#buildr, com.acme.zz.Outer#buildr, com.acme.zz.Outer.buildr) now
        // take the member read; ResolveMemberNearMissTest pins them. The names left here have no owner at all.
        Recording lucene = recording(builderFixture());

        for (String name : List.of("Buildr", "buildr")) {
            lucene.calls.clear();
            ResolveSymbolOutcome outcome = resolve(lucene, name, null);
            assertThat(outcome.variant()).as(name).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
            assertThat(lucene.calls).as(name).allMatch(call -> call.startsWith("3:")).isNotEmpty();
            assertThat(outcome.nearMisses()).as(name).isEqualTo(new LuceneArtifactSearch() {
                {
                    index(builderFixture(), "gen-1");
                }
            }.resolveSymbolNearMisses(SymbolNameForm.classify(name).getFirst().simpleName(), null, 5));
        }
    }

    @Test
    void anAmbiguousDottedFormWhoseFirstInterpretationIsATypeTakesTheDottedRead() {
        Recording lucene = recording(builderFixture());

        // CONSTANT_CASE needs an underscore: Outer.BUILDER_KEY classifies as TYPE then MEMBER.
        assertThat(SymbolNameForm.classify("com.acme.zz.Outer.BUILDER_KEY")).hasSize(2);
        ResolveSymbolOutcome constantCase = resolve(lucene, "com.acme.zz.Outer.BUILDER_KEY", null);
        assertThat(constantCase.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(lucene.calls).containsExactly("4:BUILDER_KEY|null|5|com.acme.zz.Outer.BUILDER_KEY");

        lucene.calls.clear();
        assertThat(SymbolNameForm.classify("com.acme.zz.Outer._Builder")).hasSize(2);
        ResolveSymbolOutcome mixedTail = resolve(lucene, "com.acme.zz.Outer._Builder", null);
        assertThat(mixedTail.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(lucene.calls).containsExactly("4:_Builder|null|5|com.acme.zz.Outer._Builder");
    }

    @Test
    void aDottedNameThatResolvesCarriesNoNearMissesAndScansNone() {
        Recording lucene = recording(builderFixture());

        ResolveSymbolOutcome outcome = resolve(lucene, "com.acme.ledger.Outer.Builder", null);

        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(outcome.nearMisses()).isEmpty();
        assertThat(lucene.calls).isEmpty();
    }

    @Test
    void onlyARecognisedKindNarrowsTheDottedRead() {
        Recording lucene = recording(builderFixture());

        ResolveSymbolOutcome narrowed = resolve(lucene, "com.acme.zz.Outer.Builder", "java.class");
        assertThat(lucene.calls).containsExactly("4:Builder|java.class|5|com.acme.zz.Outer.Builder");
        assertThat(narrowed.nearMisses()).extracting(NearMissCandidate::artifactId)
                .containsExactly("java.class:a.x.Builder", "java.class:org.other.Builder");

        lucene.calls.clear();
        ResolveSymbolOutcome unrecognised = resolve(lucene, "com.acme.zz.Outer.Builder", "java.nonsense");
        assertThat(codes(unrecognised)).contains(ResolveDiagnosticCodes.INVALID_KIND);
        assertThat(lucene.calls).containsExactly("4:Builder|null|5|com.acme.zz.Outer.Builder");
        assertThat(unrecognised.nearMisses().getFirst().artifactId()).isEqualTo(RECORD);
    }

    @Test
    void anUndottedNameKeeps317sCutPastTwoHundredSameNameRows() {
        // 205 methods named "link", then a field LINK indexed last: its id sorts before every method's, so if the
        // same-name read leaked to undotted names, the field would lead the list.
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 205; i++) {
            String owner = String.format("a.M%03d", i);
            artifacts.add(member("java.method:" + owner + "#link()", "java.method", "link", owner + "#link()", owner));
        }
        String field = "java.field:a.A#LINK";
        artifacts.add(member(field, "java.field", "LINK", "a.A#LINK", "a.A"));
        Recording lucene = recording(artifacts);

        ResolveSymbolOutcome outcome = resolve(lucene, "Link", null);

        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(outcome.nearMisses()).extracting(NearMissCandidate::artifactId)
                .hasSize(5)
                .doesNotContain(field);
        assertThat(lucene.calls).containsExactly("3:Link|null|5");
    }

    @Test
    void dottedTypeNameIsNullForEveryFormButADottedType() {
        assertThat(ResolveSymbolService.dottedTypeName(SymbolNameForm.classify("com.acme.Outer.Builder").getFirst()))
                .isEqualTo("com.acme.Outer.Builder");
        assertThat(ResolveSymbolService.dottedTypeName(SymbolNameForm.classify("Builder").getFirst())).isNull();
        assertThat(ResolveSymbolService.dottedTypeName(SymbolNameForm.classify("Outer#build").getFirst())).isNull();
        assertThat(ResolveSymbolService.dottedTypeName(SymbolNameForm.classify("com.acme.Outer.build").getFirst()))
                .isNull();
        assertThat(ResolveSymbolService.dottedTypeName(
                new SymbolNameForm.Interpretation(SymbolNameForm.FormKind.TYPE, "Builder", "  ", null))).isNull();
        assertThat(ResolveSymbolService.dottedTypeName(
                new SymbolNameForm.Interpretation(SymbolNameForm.FormKind.MEMBER, "Builder", "a.Builder", null)))
                .as("a MEMBER interpretation never takes the dotted read, whatever it carries")
                .isNull();
    }

    // --- fixtures --------------------------------------------------------------------------------------------------

    /** Records each near-miss read as "3:simple|kind|cap" or "4:simple|kind|cap|dotted". */
    private static final class Recording extends LuceneArtifactSearch {
        private final List<String> calls = new ArrayList<>();
        private boolean inDotted;

        @Override
        public synchronized List<NearMissCandidate> resolveSymbolNearMisses(
                String simpleName, String kindHintOrNull, int returnCap) {
            if (!inDotted) {
                calls.add("3:" + simpleName + "|" + kindHintOrNull + "|" + returnCap);
            }
            return super.resolveSymbolNearMisses(simpleName, kindHintOrNull, returnCap);
        }

        @Override
        public synchronized List<NearMissCandidate> resolveSymbolNearMisses(
                String simpleName, String kindHintOrNull, int returnCap, String dottedQualifiedNameOrNull) {
            calls.add("4:" + simpleName + "|" + kindHintOrNull + "|" + returnCap + "|" + dottedQualifiedNameOrNull);
            inDotted = true;
            try {
                return super.resolveSymbolNearMisses(simpleName, kindHintOrNull, returnCap, dottedQualifiedNameOrNull);
            } finally {
                inDotted = false;
            }
        }
    }

    private static Recording recording(List<Artifact> artifacts) {
        Recording lucene = new Recording();
        // As the Java plugin declares it: members carry containingType, which the TYPE branch reads to drop them.
        // Without the projection the attribute is not indexed and every member would compete as a type.
        Map<String, List<StructuralAttribute>> projection = new java.util.LinkedHashMap<>();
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

    private static List<String> codes(ResolveSymbolOutcome outcome) {
        return outcome.diagnostics().stream().map(Diagnostic::code).toList();
    }

    /** A member: it carries {@code containingType}, so the TYPE branch never lets it compete as a type. */
    private static Artifact member(String id, String kind, String name, String qn, String owner) {
        Evidence evidence = new Evidence("p", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qn, "s", "t", "F.java:L1", Map.of("containingType", owner), "p",
                "gen-1", List.of(evidence));
    }

    private static Artifact artifact(String id, String kind, String name, String qn) {
        Evidence evidence = new Evidence("p", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qn, "s", "t", "F.java:L1", Map.of(), "p", "gen-1",
                List.of(evidence));
    }
}
