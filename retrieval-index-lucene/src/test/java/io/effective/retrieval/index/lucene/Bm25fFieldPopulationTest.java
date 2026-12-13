package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.SearchWeightedFields;
import io.effective.retrieval.core.api.model.MatchPhase;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.lucene.document.Document;
import org.junit.jupiter.api.Test;

/**
 * Feature 092 (T009, FR-001/FR-004/FR-005 + D4): the index-time derivation helper populates the three
 * weighted analyzed fields ({@code headingText}/{@code bodyText}/{@code codeRefsText}) correctly per
 * artifact kind. The fields are un-stored, but the in-memory {@link Document} still carries their
 * analyzed string value via {@code getField(name).stringValue()} (Store.NO only affects persistence),
 * so we assert exact per-field population here.
 *
 * <ul>
 *   <li>doc.section (Markdown): heading + headingPath → headingText; codeRefs → codeRefsText; body =
 *       searchableText.
 *   <li>javadoc.method: heading/codeRefs EMPTY (D4 — Javadoc has no distinct heading/codeRefs in v1);
 *       body = searchableText.
 *   <li>java.method: heading/codeRefs EMPTY; body == searchableText (FR-005 code-artifact aliasing).
 * </ul>
 */
class Bm25fFieldPopulationTest {

    private static String field(Document d, String name) {
        return d.getField(name) == null ? null : d.getField(name).stringValue();
    }

    @Test
    void docSectionPopulatesHeadingBodyAndCodeRefs() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("docKind", "guide");
        fields.put("heading", "Transaction Management");
        fields.put("headingPath", "Guide > Transaction Management");
        fields.put("codeRefs", List.of("org.example.TxService", "commit()"));
        Evidence e = new Evidence("markdown", "docs/g.md", 1, 1, "", "r", Confidence.EXACT);
        Artifact a = new Artifact("doc.section:docs/g.md#tx", "doc.section", "root",
                "Transaction Management", "docs/g.md#tx", "s",
                "Guide > Transaction Management transaction body prose", "docs/g.md",
                Map.copyOf(fields), "markdown", "g", List.of(e));

        Document d = ArtifactSearchDocument.fromArtifact(a);

        assertThat(field(d, LuceneIndexSchema.HEADING_TEXT))
                .isEqualTo("Transaction Management Guide > Transaction Management");
        assertThat(field(d, LuceneIndexSchema.CODE_REFS_TEXT))
                .isEqualTo("org.example.TxService\ncommit()");
        // body aliases exactly the string searchableText receives.
        assertThat(field(d, LuceneIndexSchema.BODY_TEXT))
                .isEqualTo("Guide > Transaction Management transaction body prose");
        // searchableText itself is retained verbatim and still STORED.
        assertThat(field(d, LuceneIndexSchema.SEARCHABLE_TEXT))
                .isEqualTo("Guide > Transaction Management transaction body prose");
    }

    @Test
    void javadocMethodHasEmptyHeadingAndCodeRefsButPopulatedBody() {
        // D4: a javadoc.* artifact carries no "heading"/"codeRefs" doc keys, so those weighted fields
        // are empty; the Javadoc win is body weighting only.
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("docKind", "javadoc");
        fields.put("docBody", "Saves a patient transaction.");
        Evidence e = new Evidence("javadoc", "apidocs/Api.html", 1, 1, "", "r", Confidence.EXACT);
        Artifact a = new Artifact("javadoc.method:org.example.Api#save", "javadoc.method", "root",
                "save", "org.example.Api#save", "s", "save Saves a patient transaction.",
                "apidocs/Api.html", Map.copyOf(fields), "javadoc", "g", List.of(e));

        Document d = ArtifactSearchDocument.fromArtifact(a);

        assertThat(field(d, LuceneIndexSchema.HEADING_TEXT)).isEmpty();
        assertThat(field(d, LuceneIndexSchema.CODE_REFS_TEXT)).isEmpty();
        assertThat(field(d, LuceneIndexSchema.BODY_TEXT))
                .isEqualTo("save Saves a patient transaction.");
    }

    @Test
    void javaMethodHasEmptyHeadingAndCodeRefsAndBodyEqualsSearchableText() {
        Artifact a = LuceneArtifactSearchFixtures.artifact(
                "java.method:com.example.Svc#run", "java.method", "core", "run",
                "com.example.Svc#run", "run service transaction handler",
                "module/src/main/java/com/example/Svc.java");

        Document d = ArtifactSearchDocument.fromArtifact(a);

        assertThat(field(d, LuceneIndexSchema.HEADING_TEXT)).isEmpty();
        assertThat(field(d, LuceneIndexSchema.CODE_REFS_TEXT)).isEmpty();
        assertThat(field(d, LuceneIndexSchema.BODY_TEXT)).isEqualTo("run service transaction handler");
        assertThat(field(d, LuceneIndexSchema.BODY_TEXT))
                .isEqualTo(field(d, LuceneIndexSchema.SEARCHABLE_TEXT));
    }

    @Test
    void genericSdkHeadingKeyRoutesContentIntoHeadingTextOnANonDocArtifact() {
        // FR-004: the generic SDK seam works WITHOUT Javadoc/Markdown coupling. A NON-doc kind
        // (java.method) that has no doc-meta heading/headingPath keys populates SearchWeightedFields.HEADING
        // directly; that content MUST land in headingText (the doc-meta fallback would yield empty here).
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(SearchWeightedFields.HEADING, "Transaction Boundary Manager");
        Evidence e = new Evidence("custom-plugin", "src/main/java/com/example/Tx.java", 1, 1, "", "r",
                Confidence.EXACT);
        Artifact a = new Artifact("java.method:com.example.Tx#commit", "java.method", "core", "commit",
                "com.example.Tx#commit", "s", "commit body prose without the heading term",
                "src/main/java/com/example/Tx.java", Map.copyOf(fields), "custom-plugin", "g", List.of(e));

        Document d = ArtifactSearchDocument.fromArtifact(a);

        // The SDK key content reached headingText even though this kind has no doc-meta heading keys.
        assertThat(field(d, LuceneIndexSchema.HEADING_TEXT)).isEqualTo("Transaction Boundary Manager");
        // bodyText still aliases searchableText (FR-005); codeRefs absent → empty (no SDK key, no doc key).
        assertThat(field(d, LuceneIndexSchema.BODY_TEXT)).isEqualTo("commit body prose without the heading term");
        assertThat(field(d, LuceneIndexSchema.CODE_REFS_TEXT)).isEmpty();
    }

    @Test
    void genericSdkHeadingKeyAppliesHeadingWeightingEndToEnd() {
        // FR-004 end-to-end: the SDK-populated heading earns the heading weight (×3.0) so a generic plugin's
        // heading term outranks a body-only mention of the same term, with NO Javadoc/Markdown coupling.
        Map<String, Object> headingFields = new LinkedHashMap<>();
        headingFields.put(SearchWeightedFields.HEADING, "Reconciliation Strategy");
        Evidence he = new Evidence("custom-plugin", "src/main/java/com/example/H.java", 1, 1, "", "r",
                Confidence.EXACT);
        Artifact headingArtifact = new Artifact("java.method:com.example.H#x", "java.method", "core",
                "xMethod", "com.example.H#x", "s", "h body prose unrelated",
                "src/main/java/com/example/H.java", Map.copyOf(headingFields), "custom-plugin", "g",
                List.of(he));
        Artifact bodyArtifact = LuceneArtifactSearchFixtures.artifact(
                "java.method:com.example.B#y", "java.method", "core", "yMethod", "com.example.B#y",
                "reconciliation body mention here", "src/main/java/com/example/B.java");

        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(headingArtifact, bodyArtifact));
        List<RankedResult> results = search.search("reconciliation", null, null,
                LuceneArtifactSearchFixtures.DEFAULT_CONTROLS);

        RankedResult heading = results.stream()
                .filter(r -> r.artifactId().equals("java.method:com.example.H#x")).findFirst().orElseThrow();
        RankedResult body = results.stream()
                .filter(r -> r.artifactId().equals("java.method:com.example.B#y")).findFirst().orElseThrow();
        assertThat(heading.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(body.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(heading.rank()).isLessThan(body.rank());
    }

    @Test
    void emptyHeadingAndCodeRefsYieldEmptyFieldsNotNull() {
        // A doc.section with empty heading/codeRefs (e.g. a no-code section) → empty, not null/NaN.
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("docKind", "guide");
        fields.put("heading", "");
        fields.put("headingPath", "");
        fields.put("codeRefs", List.of());
        Evidence e = new Evidence("markdown", "docs/g.md", 1, 1, "", "r", Confidence.EXACT);
        Artifact a = new Artifact("doc.section:docs/g.md#empty", "doc.section", "root", "x",
                "docs/g.md#empty", "s", "plain prose body", "docs/g.md",
                Map.copyOf(fields), "markdown", "g", List.of(e));

        Document d = ArtifactSearchDocument.fromArtifact(a);

        assertThat(field(d, LuceneIndexSchema.HEADING_TEXT)).isEmpty();
        assertThat(field(d, LuceneIndexSchema.CODE_REFS_TEXT)).isEmpty();
        assertThat(field(d, LuceneIndexSchema.BODY_TEXT)).isEqualTo("plain prose body");
    }

    @Test
    void storedIdDefersFlattenIntoSearchableTextAndBody() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("visibility", "public");
        Evidence e = new Evidence("java-source", "src/F.java", 1, 1, "F", "r", Confidence.EXACT);
        Artifact a = new Artifact("java.class:F", "java.class", "root", "F", "F", "Java class F",
                "java.class:F", "src/F.java", fields, "java-source", "g", List.of(e));

        Document d = ArtifactSearchDocument.fromArtifact(a);

        assertThat(field(d, LuceneIndexSchema.SEARCHABLE_TEXT))
                .isEqualTo("java.class:F java.class F F public");
        assertThat(field(d, LuceneIndexSchema.BODY_TEXT))
                .isEqualTo(field(d, LuceneIndexSchema.SEARCHABLE_TEXT));
    }
}
