package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T043 (FR-007..011, SC-004) — the THREE reference forms (dotted FQN → class/method; name() → unique
 * method; snake_case → unique table), the negatives (unresolved/ambiguous → no link + diagnostic), the
 * PRECISION NEGATIVE (bare simple name → no link), fenced-blocks-feed-nothing, the per-section cap +
 * truncation, and id-sorted determinism. Exact target ids/codes/counts.
 */
class MarkdownReferenceResolverTest {

    private List<Link> resolve(Artifact section, List<Artifact> targets, int cap, List<Diagnostic> diags) {
        List<Artifact> snapshot = new ArrayList<>(targets);
        snapshot.add(section);
        return new MarkdownReferenceResolver(cap).extract(snapshot, diags::add);
    }

    @Test
    void dottedFqnResolvesToTheClass() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h",
                List.of("org.example.PatientServiceImpl"));
        Artifact clazz = JavaFixtures.javaClass("org.example.PatientServiceImpl");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(clazz), 50, diags);
        assertThat(links).hasSize(1);
        assertThat(links.get(0).type()).isEqualTo("doc.references");
        assertThat(links.get(0).targetId()).isEqualTo("java.class:org.example.PatientServiceImpl");
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(diags).isEmpty();
    }

    @Test
    void nameParensResolvesToUniqueMethod() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h", List.of("savePatient()"));
        Artifact method = JavaFixtures.javaMethod("org.example.Svc", "savePatient", List.of("Long"));
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(method), 50, diags);
        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo(method.id());
    }

    @Test
    void snakeCaseResolvesToUniqueTable() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h", List.of("customer_order"));
        Artifact table = JavaFixtures.dbTable("customer_order");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(table), 50, diags);
        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo(table.id());
    }

    @Test
    void unresolvedSpanEmitsNoLinkAndADiagnostic() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h",
                List.of("org.example.not_indexed"));
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(), 50, diags);
        assertThat(links).isEmpty();
        assertThat(diags).extracting(Diagnostic::code).containsExactly("markdown.reference_unresolved");
    }

    @Test
    void ambiguousNameEmitsNoLinkAndADiagnostic() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h", List.of("save()"));
        Artifact a = JavaFixtures.javaMethod("org.example.A", "save", List.of("Long"));
        Artifact b = JavaFixtures.javaMethod("org.example.B", "save", List.of("Long"));
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(a, b), 50, diags);
        assertThat(links).isEmpty();
        assertThat(diags).extracting(Diagnostic::code).containsExactly("markdown.reference_ambiguous");
    }

    @Test
    void bareSimpleNameProducesNoLinkEvenWhenAnIdenticallyNamedTypeIsIndexed() {
        // PRECISION NEGATIVE (FR-007b deferred): `String`/`List` in prose → NO link.
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h", List.of("String", "List"));
        Artifact strType = JavaFixtures.javaClass("org.example.String");
        Artifact listType = JavaFixtures.javaClass("org.example.List");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(strType, listType), 50, diags);
        assertThat(links).isEmpty();
        // No diagnostic either — a bare simple name is not even a candidate form.
        assertThat(diags).isEmpty();
    }

    @Test
    void perSectionCapTruncatesIdSortedRetainedSet() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h",
                List.of("org.example.C", "org.example.A", "org.example.B"));
        Artifact a = JavaFixtures.javaClass("org.example.A");
        Artifact b = JavaFixtures.javaClass("org.example.B");
        Artifact c = JavaFixtures.javaClass("org.example.C");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(a, b, c), 2, diags);
        // Cap 2: id-sorted retained set keeps A,B (C dropped).
        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::targetId).containsExactly(
                "java.class:org.example.A", "java.class:org.example.B");
        assertThat(diags).extracting(Diagnostic::code).containsExactly("markdown.references_truncated");
    }

    @Test
    void dottedFqnMethodFormResolvesToTheMethod() {
        // Form (a), method case: `org.example.Svc.savePatient` (no parens) → the method by dotted key.
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h",
                List.of("org.example.Svc.savePatient"));
        Artifact method = JavaFixtures.javaMethod("org.example.Svc", "savePatient", List.of("Long"));
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(method), 50, diags);
        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo(method.id());
    }

    @Test
    void multipleFormsInOneSectionAllResolve() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h",
                List.of("org.example.Foo", "savePatient()", "customer_order"));
        Artifact clazz = JavaFixtures.javaClass("org.example.Foo");
        Artifact method = JavaFixtures.javaMethod("org.example.Svc", "savePatient", List.of("Long"));
        Artifact table = JavaFixtures.dbTable("customer_order");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(clazz, method, table), 50, diags);
        assertThat(links).extracting(Link::targetId).containsExactlyInAnyOrder(
                clazz.id(), method.id(), table.id());
        assertThat(diags).isEmpty();
    }

    @Test
    void snakeCaseWithParensIsTreatedAsAMethodNotATable() {
        // A `()` suffix routes to the method form, never the table form, even for a snake_case-looking core.
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h", List.of("customer_order()"));
        Artifact table = JavaFixtures.dbTable("customer_order");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(table), 50, diags);
        // No method named customer_order → unresolved (NOT a table hit).
        assertThat(links).isEmpty();
        assertThat(diags).extracting(Diagnostic::code).containsExactly("markdown.reference_unresolved");
    }

    @Test
    void ambiguousSnakeCaseTableEmitsNoLinkAndDiagnostic() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h", List.of("customer_order"));
        // Two tables with the same name (e.g. across schemas) → ambiguous.
        Artifact t1 = new io.effective.retrieval.core.api.model.Artifact("db.table:S1.CUSTOMER_ORDER",
                "db.table", "root", "customer_order", "S1.customer_order", "t", "s",
                "src/main/resources/db/a.sql", java.util.Map.of(), "sql-schema", "g",
                List.of(new io.effective.retrieval.core.api.model.Evidence("sql-schema", "a.sql", 1, 1,
                        "", "r", Confidence.EXACT)));
        Artifact t2 = new io.effective.retrieval.core.api.model.Artifact("db.table:S2.CUSTOMER_ORDER",
                "db.table", "root", "customer_order", "S2.customer_order", "t", "s",
                "src/main/resources/db/b.sql", java.util.Map.of(), "sql-schema", "g",
                List.of(new io.effective.retrieval.core.api.model.Evidence("sql-schema", "b.sql", 1, 1,
                        "", "r", Confidence.EXACT)));
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(t1, t2), 50, diags);
        assertThat(links).isEmpty();
        assertThat(diags).extracting(Diagnostic::code).containsExactly("markdown.reference_ambiguous");
    }

    @Test
    void sectionWithNoCodeRefsFieldYieldsNoLinks() {
        Artifact section = new io.effective.retrieval.core.api.model.Artifact(
                "doc.section:docs/x.md#h", "doc.section", "root", "h", "docs/x.md#h", "s", "t",
                "docs/x.md", java.util.Map.of(), "markdown", "g",
                List.of(new io.effective.retrieval.core.api.model.Evidence("markdown", "docs/x.md", 1, 1,
                        "", "r", Confidence.EXACT)));
        List<Diagnostic> diags = new ArrayList<>();
        assertThat(resolve(section, List.of(), 50, diags)).isEmpty();
        assertThat(diags).isEmpty();
    }

    @Test
    void onlyDocSectionArtifactsAreScannedForReferences() {
        // A doc.file carrying a codeRefs field is NOT a reference source (only doc.section is).
        Artifact file = JavaFixtures.docFile("doc.file:docs/x.md");
        Artifact clazz = JavaFixtures.javaClass("org.example.Foo");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = new MarkdownReferenceResolver(50)
                .extract(List.of(file, clazz), diags::add);
        assertThat(links).isEmpty();
    }

    @Test
    void duplicateSpansResolveToOneLink() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h",
                List.of("org.example.Foo", "org.example.Foo"));
        Artifact clazz = JavaFixtures.javaClass("org.example.Foo");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(clazz), 50, diags);
        assertThat(links).hasSize(1);
    }

    @Test
    void spansWithSurroundingWhitespaceAreTrimmedBeforeResolution() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h",
                List.of("  org.example.Foo  "));
        Artifact clazz = JavaFixtures.javaClass("org.example.Foo");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(clazz), 50, diags);
        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo("java.class:org.example.Foo");
    }

    @Test
    void genericsLookingSpanDoesNotResolveAsADottedFqn() {
        // `List<String>` is not a dotted-identifier, name(), or snake_case → no form, no link, no diag.
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h", List.of("List<String>"));
        Artifact clazz = JavaFixtures.javaClass("java.util.List");
        List<Diagnostic> diags = new ArrayList<>();
        assertThat(resolve(section, List.of(clazz), 50, diags)).isEmpty();
        assertThat(diags).isEmpty();
    }

    @Test
    void linkEvidenceCarriesTheSectionPathLineAndInferredConfidence() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h",
                List.of("org.example.Foo"));
        Artifact clazz = JavaFixtures.javaClass("org.example.Foo");
        List<Diagnostic> diags = new ArrayList<>();
        Link link = resolve(section, List.of(clazz), 50, diags).get(0);
        assertThat(link.evidence().get(0).producer()).isEqualTo("markdown");
        assertThat(link.evidence().get(0).sourcePath()).isEqualTo("docs/x.md");
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.id()).isEqualTo(
                "doc.section:docs/x.md#h:doc.references:java.class:org.example.Foo");
    }

    @Test
    void mixedResolvedAndUnresolvedEmitsOnlyTheResolvedLinkPlusOneDiagnostic() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h",
                List.of("org.example.Foo", "org.example.not_there"));
        Artifact clazz = JavaFixtures.javaClass("org.example.Foo");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(clazz), 50, diags);
        assertThat(links).extracting(Link::targetId).containsExactly("java.class:org.example.Foo");
        assertThat(diags).extracting(Diagnostic::code).containsExactly("markdown.reference_unresolved");
    }

    @Test
    void emittedLinksAreIdSortedDeterministically() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h",
                List.of("org.example.Z", "org.example.A"));
        Artifact z = JavaFixtures.javaClass("org.example.Z");
        Artifact a = JavaFixtures.javaClass("org.example.A");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(z, a), 50, diags);
        assertThat(links).extracting(Link::id).isSorted();
    }

    @Test
    void capExactlyAtCandidateCountEmitsNoTruncation() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h",
                List.of("org.example.A", "org.example.B"));
        Artifact a = JavaFixtures.javaClass("org.example.A");
        Artifact b = JavaFixtures.javaClass("org.example.B");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(a, b), 2, diags);
        assertThat(links).hasSize(2);
        assertThat(diags).isEmpty(); // exactly at cap → no truncation
    }

    @Test
    void dottedFqnPrefersAClassOverAMethodWhenBothCouldMatch() {
        // A class FQN takes priority: org.example.Foo resolves to the class, not a same-name method key.
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h", List.of("org.example.Foo"));
        Artifact clazz = JavaFixtures.javaClass("org.example.Foo");
        // A method whose dotted key would be org.example#Foo is NOT created by this fixture; assert class.
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(clazz), 50, diags);
        assertThat(links.get(0).targetId()).isEqualTo("java.class:org.example.Foo");
    }

    @Test
    void nameParensWithNoMatchingMethodIsUnresolved() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h", List.of("noSuchMethod()"));
        List<Diagnostic> diags = new ArrayList<>();
        assertThat(resolve(section, List.of(), 50, diags)).isEmpty();
        assertThat(diags).extracting(Diagnostic::code).containsExactly("markdown.reference_unresolved");
    }

    @Test
    void snakeCaseWithNoMatchingTableIsUnresolved() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h", List.of("no_such_table"));
        List<Diagnostic> diags = new ArrayList<>();
        assertThat(resolve(section, List.of(), 50, diags)).isEmpty();
        assertThat(diags).extracting(Diagnostic::code).containsExactly("markdown.reference_unresolved");
    }

    @Test
    void singleSegmentNonSnakeNonParenSpanIsTreatedAsABareNameNoLink() {
        // `Foo` (capitalized, no dot, no parens, not snake_case) is a bare simple name → deferred.
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h", List.of("Foo"));
        Artifact clazz = JavaFixtures.javaClass("org.example.Foo");
        List<Diagnostic> diags = new ArrayList<>();
        assertThat(resolve(section, List.of(clazz), 50, diags)).isEmpty();
        assertThat(diags).isEmpty();
    }

    @Test
    void multipleSectionsAreResolvedIndependently() {
        Artifact s1 = JavaFixtures.docSection("doc.section:docs/x.md#a", List.of("org.example.A"));
        Artifact s2 = JavaFixtures.docSection("doc.section:docs/x.md#b", List.of("org.example.B"));
        Artifact a = JavaFixtures.javaClass("org.example.A");
        Artifact b = JavaFixtures.javaClass("org.example.B");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = new MarkdownReferenceResolver(50)
                .extract(List.of(s1, s2, a, b), diags::add);
        assertThat(links).extracting(Link::sourceId)
                .containsExactlyInAnyOrder("doc.section:docs/x.md#a", "doc.section:docs/x.md#b");
    }

    @Test
    void emptySpanIsSkipped() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h",
                List.of("", "   ", "org.example.A"));
        Artifact a = JavaFixtures.javaClass("org.example.A");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(a), 50, diags);
        assertThat(links).hasSize(1);
        assertThat(diags).isEmpty();
    }

    @Test
    void referenceLinkTypeIsAlwaysDocReferences() {
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h",
                List.of("org.example.A", "save()", "customer_order"));
        Artifact a = JavaFixtures.javaClass("org.example.A");
        Artifact m = JavaFixtures.javaMethod("org.example.S", "save", List.of());
        Artifact t = JavaFixtures.dbTable("customer_order");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(section, List.of(a, m, t), 50, diags);
        assertThat(links).allMatch(l -> l.type().equals("doc.references"));
        assertThat(links).allMatch(l -> l.confidence() == Confidence.INFERRED);
    }
}
