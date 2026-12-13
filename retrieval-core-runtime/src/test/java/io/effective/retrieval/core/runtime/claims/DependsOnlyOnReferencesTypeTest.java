package io.effective.retrieval.core.runtime.claims;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.claims.ClaimEvidence;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 493 (T013, FR-007-FR-011, TQ-002/TQ-003): every branch of the {@code depends-only-on} token change on
 * hand-built snapshots. Each case asserts the verdict, the witnesses and the whole evidence list.
 */
class DependsOnlyOnReferencesTypeTest {

    private static final String META = "architecture claim over module/type metadata; no single source line";
    private static final String ABSENT =
            "dependency sources: calls, supertypes, imports (type-reference links not present in index)";

    private final ClaimEvaluator evaluator = new ClaimEvaluator();
    private final List<Artifact> artifacts = new ArrayList<>();
    private final List<Link> links = new ArrayList<>();

    private static String held(int added, int removed) {
        return "dependency sources: calls, supertypes, imports, type references (+" + added + " added, -" + removed
                + " unused imports removed)";
    }

    // ===== fixture builders =====

    private DependsOnlyOnReferencesTypeTest type(String id, String qn, String path, Map<String, Object> fields) {
        String name = qn.isBlank() ? "T" : qn.substring(qn.lastIndexOf('.') + 1);
        artifacts.add(new Artifact(id, id.substring(0, id.indexOf(':')), "m", name, qn, name, name, path, fields,
                "test", "g", List.of(new Evidence("test", path == null ? "x" : path, 1, 1, "s", "f",
                        Confidence.EXACT))));
        return this;
    }

    private DependsOnlyOnReferencesTypeTest target(String id, String qn) {
        return type(id, qn, "src/" + qn.replace('.', '/') + ".java", Map.of());
    }

    private static Map<String, Object> subjectFields(List<String> normal, List<String> staticImports,
                                                     List<String> wildcard) {
        Map<String, Object> imports = new LinkedHashMap<>();
        imports.put("normal", normal);
        imports.put("static", staticImports);
        imports.put("wildcard", wildcard);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("superclass", "");
        fields.put("interfaces", List.of());
        fields.put("imports", imports);
        return fields;
    }

    private DependsOnlyOnReferencesTypeTest subject(String path, List<String> normal) {
        return type("java.class:a.S", "a.S", path, subjectFields(normal, List.of(), List.of()));
    }

    private DependsOnlyOnReferencesTypeTest ref(String from, String to, Confidence c, boolean importOnly,
                                                List<String> members) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sites", List.of(importOnly ? "import-unused" : "field"));
        fields.put("importOnly", importOnly);
        fields.put("defaultWalk", importOnly ? "exclude" : "leaf");
        fields.put("members", members);
        links.add(new Link("references_type:" + from + "->" + to, from, to, "references_type", c, "r", fields,
                "test", "g", List.of(new Evidence("test", "x.java", 1, 1, "s", "f", c))));
        return this;
    }

    private DependsOnlyOnReferencesTypeTest raw(String from, String to, String type, Map<String, Object> fields) {
        links.add(new Link(type + ":" + from + "->" + to, from, to, type, Confidence.EXACT, "r", fields, "test", "g",
                List.of(new Evidence("test", "x.java", 1, 1, "s", "f", Confidence.EXACT))));
        return this;
    }

    private DependsOnlyOnReferencesTypeTest link(String from, String to, String type) {
        links.add(new Link(type + ":" + from + "->" + to, from, to, type, Confidence.EXACT, "r", Map.of(), "test",
                "g", List.of(new Evidence("test", "x.java", 1, 1, "s", "f", Confidence.EXACT))));
        return this;
    }

    private ClaimResult check(String subject, String allowed) {
        GraphSnapshot g = new GraphSnapshotStore().build("g", "g", artifacts, links);
        FactClaim claim = new FactClaim(ClaimPredicate.DEPENDS_ONLY_ON, ClaimReference.of(subject), null, null,
                List.of(), null, allowed, null);
        return evaluator.evaluateInherited(g, null, claim, subject);
    }

    private static void assertResult(ClaimResult r, ClaimVerdict verdict, List<String> witnesses, String sources) {
        assertThat(r.verdict()).isEqualTo(verdict);
        assertThat(r.witnesses()).containsExactlyElementsOf(witnesses);
        assertThat(r.evidence()).containsExactly(ClaimEvidence.structural(META), ClaimEvidence.structural(sources));
    }

    // ===== FR-007: link targets are dependencies =====

    @Test
    void anExactLinkTargetIsADependency() {
        subject("src/a/S.java", List.of()).target("java.class:c.T", "c.T")
                .ref("java.class:a.S", "java.class:c.T", Confidence.EXACT, false, List.of());
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("c.T"), held(1, 0));
    }

    @Test
    void anInferredLinkTargetIsADependencyToo() {
        subject("src/a/S.java", List.of()).target("java.class:c.T", "c.T")
                .ref("java.class:a.S", "java.class:c.T", Confidence.INFERRED, false, List.of());
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("c.T"), held(1, 0));
    }

    @Test
    void aTargetWithoutAQualifiedNameFallsBackToItsId() {
        subject("src/a/S.java", List.of()).type("java.class:c.T", "", "src/c/T.java", Map.of())
                .ref("java.class:a.S", "java.class:c.T", Confidence.EXACT, false, List.of());
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("java.class:c.T"), held(1, 0));
    }

    @Test
    void aTargetAlreadyNamedByAnotherSourceIsNotCountedAsAdded() {
        subject("src/a/S.java", List.of("c.T")).target("java.class:c.T", "c.T")
                .ref("java.class:a.S", "java.class:c.T", Confidence.EXACT, false, List.of());
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("c.T"), held(0, 0));
    }

    @Test
    void aTargetInsideTheAllowedPackageKeepsTheClaimConfirmed() {
        subject("src/a/S.java", List.of()).target("java.class:a.U", "a.U")
                .ref("java.class:a.S", "java.class:a.U", Confidence.EXACT, false, List.of());
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.CONFIRMED, List.of("a.U"), held(1, 0));
    }

    // ===== FR-008: provably unused imports =====

    @Test
    void anImportWithAnImportOnlyLinkIsRemoved() {
        subject("src/a/S.java", List.of("b.U")).target("java.class:b.U", "b.U")
                .ref("java.class:a.S", "java.class:b.U", Confidence.EXACT, true, List.of());
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.CONFIRMED, List.of(), held(0, 1));
    }

    @Test
    void anImportWithoutAnImportOnlyLinkIsKept() {
        // (a) no link at all: today's token.
        subject("src/a/S.java", List.of("b.U")).target("java.class:b.U", "b.U")
                .ref("java.class:a.X", "java.class:b.U", Confidence.EXACT, false, List.of())
                .target("java.class:a.X", "a.X");
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("b.U"), held(0, 0));
    }

    @Test
    void anImportWhoseLinkIsUsedIsKept() {
        subject("src/a/S.java", List.of("b.U")).target("java.class:b.U", "b.U")
                .ref("java.class:a.S", "java.class:b.U", Confidence.EXACT, false, List.of());
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("b.U"), held(0, 0));
    }

    @Test
    void aSupertypeClauseInTheSameFileKeepsTheImport() {
        // (b) 490 FR-003: an extends clause is not a site, so its import looks unused.
        subject("src/a/S.java", List.of("b.U")).target("java.class:b.U", "b.U")
                .ref("java.class:a.S", "java.class:b.U", Confidence.EXACT, true, List.of())
                .link("java.class:a.S", "java.class:b.U", "extends");
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("b.U"), held(0, 0));
    }

    @Test
    void aNestedTypesImplementsClauseInTheSameFileKeepsTheImport() {
        subject("src/a/S.java", List.of("b.U")).target("java.interface:b.U", "b.U")
                .type("java.class:a.S.In", "a.S.In", "src/a/S.java", Map.of())
                .ref("java.class:a.S", "java.interface:b.U", Confidence.EXACT, true, List.of())
                .link("java.class:a.S.In", "java.interface:b.U", "implements");
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("b.U"), held(0, 0));
    }

    @Test
    void aSupertypeWrittenThroughTheImportKeepsIt() {
        // Diff gate r1: `import b.Holder;` + `class S extends Holder.Base`: the extends link targets the nested type.
        subject("src/a/S.java", List.of("b.Holder")).target("java.class:b.Holder", "b.Holder")
                .type("java.class:b.Holder.Base", "b.Holder.Base", "src/b/Holder.java", Map.of())
                .ref("java.class:a.S", "java.class:b.Holder", Confidence.EXACT, true, List.of())
                .link("java.class:a.S", "java.class:b.Holder.Base", "extends");
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("b.Holder"), held(0, 0));
    }

    @Test
    void aSupertypeWhoseNameOnlyStartsWithTheImportDoesNotKeepIt() {
        subject("src/a/S.java", List.of("b.Holder")).target("java.class:b.Holder", "b.Holder")
                .target("java.class:b.HolderBase", "b.HolderBase")
                .ref("java.class:a.S", "java.class:b.Holder", Confidence.EXACT, true, List.of())
                .link("java.class:a.S", "java.class:b.HolderBase", "implements");
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.CONFIRMED, List.of(), held(0, 1));
    }

    @Test
    void aNestedTypesSupertypeWrittenThroughTheImportIsTheRecordedResidual() {
        // R6 residual (diff gate r1): `class S { static class In extends Holder.Base {} }`. No bounded read finds
        // a file's nested types, and the extractor does not count the qualifier as an import use, so the token is
        // removed. Zero occurrences on OpenMRS and Shopizer; pinned so a fix shows up as a deliberate change.
        subject("src/a/S.java", List.of("b.Holder")).target("java.class:b.Holder", "b.Holder")
                .type("java.class:b.Holder.Base", "b.Holder.Base", "src/b/Holder.java", Map.of())
                .type("java.class:a.S.In", "a.S.In", "src/a/S.java", Map.of())
                .ref("java.class:a.S", "java.class:b.Holder", Confidence.EXACT, true, List.of())
                .link("java.class:a.S.In", "java.class:b.Holder.Base", "extends");
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.CONFIRMED, List.of(), held(0, 1));
    }

    @Test
    void aSupertypeClauseInAnotherFileDoesNotKeepTheImport() {
        subject("src/a/S.java", List.of("b.U")).target("java.class:b.U", "b.U")
                .target("java.class:a.Other", "a.Other")
                .ref("java.class:a.S", "java.class:b.U", Confidence.EXACT, true, List.of())
                .link("java.class:a.Other", "java.class:b.U", "extends");
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.CONFIRMED, List.of(), held(0, 1));
    }

    @Test
    void aSourceLocationLineSuffixIsNotPartOfThePath() {
        subject("src/a/S.java:1", List.of("b.U")).target("java.class:b.U", "b.U")
                .type("java.class:a.S.In", "a.S.In", "src/a/S.java:7", Map.of())
                .ref("java.class:a.S", "java.class:b.U", Confidence.EXACT, true, List.of())
                .link("java.class:a.S.In", "java.class:b.U", "extends");
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("b.U"), held(0, 0));
    }

    @Test
    void aSupertypeSourceWithoutAPathNeverMatches() {
        subject("src/a/S.java", List.of("b.U")).target("java.class:b.U", "b.U")
                .type("java.class:a.NoPath", "a.NoPath", null, Map.of())
                .type("java.class:a.Blank", "a.Blank", " ", Map.of())
                .ref("java.class:a.S", "java.class:b.U", Confidence.EXACT, true, List.of())
                .link("java.class:a.NoPath", "java.class:b.U", "extends")
                .link("java.class:a.Blank", "java.class:b.U", "implements");
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.CONFIRMED, List.of(), held(0, 1));
    }

    @Test
    void aSubjectWithoutAPathRemovesNothing() {
        subject(null, List.of("b.U")).target("java.class:b.U", "b.U")
                .type("java.class:a.NoPath", "a.NoPath", null, Map.of())
                .ref("java.class:a.S", "java.class:b.U", Confidence.EXACT, true, List.of())
                .link("java.class:a.NoPath", "java.class:b.U", "extends");
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("b.U"), held(0, 0));
    }

    @Test
    void aNestedSubjectKeepsEveryToken() {
        // (c) a nested type carries the file's imports but never receives an importOnly link of its own. The index
        // records nesting only by the qualified name (no containingType field on a type), here with the outer type
        // present under each kind a parent can have; the importOnly link is hypothetical, so only (c) keeps b.U.
        for (String outerKind : List.of("java.class", "java.interface", "java.enum", "java.record",
                "java.annotation")) {
            DependsOnlyOnReferencesTypeTest t = new DependsOnlyOnReferencesTypeTest();
            t.type(outerKind + ":a.S", "a.S", "src/a/S.java", Map.of())
                    .type("java.class:a.S.In", "a.S.In", "src/a/S.java",
                            subjectFields(List.of("b.U"), List.of(), List.of()))
                    .target("java.class:b.U", "b.U")
                    .ref("java.class:a.S.In", "java.class:b.U", Confidence.EXACT, true, List.of());
            assertResult(t.check("java.class:a.S.In", "a"), ClaimVerdict.REFUTED, List.of("b.U"), held(0, 0));
        }
    }

    @Test
    void aDottedNameWhoseParentIsNotATypeIsTopLevel() {
        // A package segment (or a non-type artifact sharing the parent's spelling) never makes a subject nested.
        type("java.method:a", "a", "src/a.java", Map.of())
                .type("java.class:a.S", "a.S", "src/a/S.java", subjectFields(List.of("b.U"), List.of(), List.of()))
                .target("java.class:b.U", "b.U")
                .ref("java.class:a.S", "java.class:b.U", Confidence.EXACT, true, List.of());
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.CONFIRMED, List.of(), held(0, 1));
    }

    @Test
    void staticAndOnDemandTokensAreNeverRemoved() {
        type("java.class:a.S", "a.S", "src/a/S.java", subjectFields(List.of(), List.of("b.U"), List.of("b.U")))
                .target("java.class:b.U", "b.U")
                .ref("java.class:a.S", "java.class:b.U", Confidence.EXACT, true, List.of());
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("b.U"), held(0, 0));
    }

    @Test
    void anExternalImportIsKept() {
        subject("src/a/S.java", List.of("java.util.List"));
        // An index holding the link type elsewhere, so the held text is served.
        target("java.class:a.X", "a.X").target("java.class:a.Y", "a.Y")
                .ref("java.class:a.X", "java.class:a.Y", Confidence.EXACT, false, List.of());
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("java.util.List"), held(0, 0));
    }

    @Test
    void anImportUsedOnlyByASiblingTopLevelTypeIsKept() {
        // The sibling's link is used; the subject has no importOnly link, so clause (a) fails.
        subject("src/a/S.java", List.of("b.U")).target("java.class:b.U", "b.U")
                .type("java.class:a.Sib", "a.Sib", "src/a/S.java", Map.of())
                .ref("java.class:a.Sib", "java.class:b.U", Confidence.EXACT, false, List.of());
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("b.U"), held(0, 0));
    }

    @Test
    void removalAndAdditionCountTogether() {
        subject("src/a/S.java", List.of("b.U", "b.V")).target("java.class:b.U", "b.U").target("java.class:b.V", "b.V")
                .target("java.class:c.T", "c.T")
                .ref("java.class:a.S", "java.class:b.U", Confidence.EXACT, true, List.of())
                .ref("java.class:a.S", "java.class:b.V", Confidence.EXACT, true, List.of())
                .ref("java.class:a.S", "java.class:c.T", Confidence.EXACT, false, List.of());
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("c.T"), held(1, 2));
    }

    // ===== FR-009: member subjects =====

    @Test
    void aMemberReadsItsDeclaringTypesLinkThatListsIt() {
        target("java.class:a.D", "a.D").type("java.method:a.D#m(c.T)", "a.D#m(c.T)", "src/a/D.java", Map.of())
                .target("java.class:c.T", "c.T").target("java.class:c.Q", "c.Q")
                .link("java.class:a.D", "java.method:a.D#m(c.T)", "declares")
                .ref("java.class:a.D", "java.class:c.T", Confidence.EXACT, false, List.of("java.method:a.D#m(c.T)"))
                .ref("java.class:a.D", "java.class:c.Q", Confidence.EXACT, false, List.of("java.method:a.D#other()"));
        assertResult(check("java.method:a.D#m(c.T)", "a"), ClaimVerdict.REFUTED, List.of("c.T"), held(1, 0));
    }

    @Test
    void aMemberNotListedByAnyLinkGainsNothing() {
        target("java.class:a.D", "a.D").type("java.method:a.D#n()", "a.D#n()", "src/a/D.java", Map.of())
                .target("java.class:c.T", "c.T")
                .link("java.class:a.D", "java.method:a.D#n()", "declares")
                .ref("java.class:a.D", "java.class:c.T", Confidence.EXACT, false, List.of("java.method:a.D#m()"));
        assertResult(check("java.method:a.D#n()", "a"), ClaimVerdict.CONFIRMED, List.of(), held(0, 0));
    }

    @Test
    void aMemberWithoutADeclaringTypeGainsNothing() {
        type("java.method:a.D#n()", "a.D#n()", "src/a/D.java", Map.of()).target("java.class:c.T", "c.T")
                .target("java.class:a.X", "a.X")
                .ref("java.class:a.X", "java.class:c.T", Confidence.EXACT, false, List.of("java.method:a.D#n()"));
        assertResult(check("java.method:a.D#n()", "a"), ClaimVerdict.CONFIRMED, List.of(), held(0, 0));
    }

    @Test
    void anImportOnlyLinkNeverListsAMember() {
        target("java.class:a.D", "a.D").type("java.method:a.D#m()", "a.D#m()", "src/a/D.java", Map.of())
                .target("java.class:c.T", "c.T")
                .link("java.class:a.D", "java.method:a.D#m()", "declares")
                .ref("java.class:a.D", "java.class:c.T", Confidence.EXACT, true, List.of("java.method:a.D#m()"));
        assertResult(check("java.method:a.D#m()", "a"), ClaimVerdict.CONFIRMED, List.of(), held(0, 0));
    }

    @Test
    void theFirstDeclaringTypeBySourceIdIsRead() {
        target("java.class:a.D1", "a.D1").target("java.class:a.D2", "a.D2")
                .type("java.method:a.D1#m()", "a.D1#m()", "src/a/D1.java", Map.of())
                .target("java.class:c.T", "c.T").target("java.class:c.Q", "c.Q")
                .link("java.class:a.D2", "java.method:a.D1#m()", "declares")
                .link("java.class:a.D1", "java.method:a.D1#m()", "declares")
                .ref("java.class:a.D1", "java.class:c.T", Confidence.EXACT, false, List.of("java.method:a.D1#m()"))
                .ref("java.class:a.D2", "java.class:c.Q", Confidence.EXACT, false, List.of("java.method:a.D1#m()"));
        assertResult(check("java.method:a.D1#m()", "a"), ClaimVerdict.REFUTED, List.of("c.T"), held(1, 0));
    }

    // ===== Research R12: identity by the core-owned sites facet, never by link type or plugin field =====

    @Test
    void anyLinkTypeCarryingTheSitesFacetIsADependency() {
        subject("src/a/S.java", List.of()).target("java.class:c.T", "c.T")
                .raw("java.class:a.S", "java.class:c.T", "x.uses", Map.of("sites", List.of("field"),
                        "defaultWalk", "leaf"));
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("c.T"), held(1, 0));
    }

    @Test
    void aLinkOfTheProducersTypeWithoutTheSitesFacetIsNotADependency() {
        subject("src/a/S.java", List.of()).target("java.class:c.T", "c.T")
                .raw("java.class:a.S", "java.class:c.T", "references_type", Map.of("defaultWalk", "leaf"));
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.CONFIRMED, List.of(), ABSENT);
    }

    @Test
    void thePluginsImportOnlyFlagAloneDoesNotRemoveAnImport() {
        subject("src/a/S.java", List.of("b.U")).target("java.class:b.U", "b.U")
                .raw("java.class:a.S", "java.class:b.U", "references_type", Map.of("sites", List.of("field"),
                        "importOnly", true, "defaultWalk", "leaf"));
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("b.U"), held(0, 0));
    }

    @Test
    void anExcludedFacetLinkOfAnyTypeRemovesTheImport() {
        subject("src/a/S.java", List.of("b.U")).target("java.class:b.U", "b.U")
                .raw("java.class:a.S", "java.class:b.U", "x.uses", Map.of("sites", List.of("import-unused"),
                        "defaultWalk", "exclude"));
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.CONFIRMED, List.of(), held(0, 1));
    }

    /**
     * Mutation pass 3: {@code defaultWalk: exclude} alone is not import-only evidence. Only a link that also
     * carries the sites facet removes an import; any other excluded link leaves it a dependency.
     */
    @Test
    void anExcludedLinkWithoutTheSitesFacetKeepsTheImport() {
        subject("src/a/S.java", List.of("b.U")).target("java.class:b.U", "b.U")
                .raw("java.class:a.S", "java.class:b.U", "x.uses", Map.of("defaultWalk", "exclude"));
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("b.U"), ABSENT);
    }

    @Test
    void anExcludedLinkWithAnEmptySitesListKeepsTheImport() {
        subject("src/a/S.java", List.of("b.U")).target("java.class:b.U", "b.U").target("java.class:c.T", "c.T")
                .raw("java.class:a.S", "java.class:b.U", "x.uses", Map.of("sites", List.of(),
                        "defaultWalk", "exclude"))
                .raw("java.class:a.S", "java.class:c.T", "x.uses", Map.of("sites", List.of("field"),
                        "defaultWalk", "leaf"));
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("b.U"), held(1, 0));
    }

    /** Diff gate r3 (Opus): the facet survives a store round trip, so {@code hasSites} reads deserialized fields. */
    @Test
    void aSavedAndLoadedSnapshotKeepsTheFacetIdentity(@TempDir Path dir) {
        subject("src/a/S.java", List.of("b.U")).target("java.class:b.U", "b.U").target("java.class:c.T", "c.T")
                .raw("java.class:a.S", "java.class:c.T", "x.uses", Map.of("sites", List.of("field"),
                        "defaultWalk", "leaf"))
                .raw("java.class:a.S", "java.class:b.U", "x.uses", Map.of("sites", List.of("import-unused"),
                        "defaultWalk", "exclude"));
        GraphSnapshotStore store = new GraphSnapshotStore();
        Path file = dir.resolve("graph-snapshot.json");
        store.save(file, store.build("g", "g", artifacts, links));
        GraphSnapshot loaded = new GraphSnapshotStore().load(file);
        FactClaim claim = new FactClaim(ClaimPredicate.DEPENDS_ONLY_ON, ClaimReference.of("java.class:a.S"), null,
                null, List.of(), null, "a", null);
        assertResult(evaluator.evaluateInherited(loaded, null, claim, "java.class:a.S"), ClaimVerdict.REFUTED,
                List.of("c.T"), held(1, 1));
    }

    /** Presence is key presence (GraphSnapshot.holdsLinkField): a malformed empty sites list is held, not used. */
    @Test
    void anIndexWhoseOnlySitesListIsEmptySaysHeldWithNothingAdded() {
        subject("src/a/S.java", List.of()).target("java.class:c.T", "c.T")
                .raw("java.class:a.S", "java.class:c.T", "x.uses", Map.of("sites", List.of(), "defaultWalk", "leaf"));
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.CONFIRMED, List.of(), held(0, 0));
    }

    // ===== FR-011: the evidence entry on every result that reaches the scan =====

    @Test
    void anIndexWithoutTheLinkTypeSaysSoOnConfirmedAndRefuted() {
        subject("src/a/S.java", List.of("b.U"));
        type("java.class:a.Ok", "a.Ok", "src/a/Ok.java", subjectFields(List.of("a.V"), List.of(), List.of()));
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("b.U"), ABSENT);
        assertResult(check("java.class:a.Ok", "a"), ClaimVerdict.CONFIRMED, List.of("a.V"), ABSENT);
    }

    @Test
    void aHeldLinkTypeWithNoneOfTheSubjectsSaysZeroOnConfirmedAndRefuted() {
        subject("src/a/S.java", List.of("b.U"));
        type("java.class:a.Ok", "a.Ok", "src/a/Ok.java", subjectFields(List.of("a.V"), List.of(), List.of()));
        target("java.class:a.X", "a.X").target("java.class:a.Y", "a.Y")
                .ref("java.class:a.X", "java.class:a.Y", Confidence.EXACT, false, List.of());
        assertResult(check("java.class:a.S", "a"), ClaimVerdict.REFUTED, List.of("b.U"), held(0, 0));
        assertResult(check("java.class:a.Ok", "a"), ClaimVerdict.CONFIRMED, List.of("a.V"), held(0, 0));
    }

    @Test
    void aSubjectAbsentFromTheSnapshotGetsNoEntry() {
        target("java.class:a.X", "a.X");
        ClaimResult r = check("java.class:a.Missing", "a");
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        assertThat(r.evidence()).hasSize(1);
        assertThat(r.evidence().get(0).detail()).doesNotStartWith("dependency sources");
    }

    @Test
    void theSourcesTextIsFixed() {
        assertThat(ClaimEvaluator.dependencySourcesText(false, 3, 4)).isEqualTo(ABSENT);
        assertThat(ClaimEvaluator.dependencySourcesText(true, 0, 0)).isEqualTo(held(0, 0));
        assertThat(ClaimEvaluator.dependencySourcesText(true, 12, 7)).isEqualTo(held(12, 7));
    }
}
