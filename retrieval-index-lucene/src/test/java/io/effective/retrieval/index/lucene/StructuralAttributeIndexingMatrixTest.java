package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralSearchDiagnosticCodes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.lucene.document.Document;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 — generic {@code attr.<key>} indexing-loop value-shape matrix NOT pinned by
 * {@code StructuralAttributeIndexingTest} / {@code NonScalarAttributeSkipTest}: a MULTI with DUPLICATE
 * values keeps both (multi-valued field), a MULTI with an EMPTY collection emits NO field and NO
 * diagnostic, an enum scalar stringifies via {@code name()}, a MULTI-declared but SCALAR-valued field
 * indexes as a single token (no diagnostic), a List-of-List value is non-scalar (skip + ONE diagnostic),
 * a blank/whitespace scalar is skipped, and a declared-but-absent attribute yields no field and no
 * diagnostic. Each row exercises a distinct branch of {@code addStructuralAttributes}.
 */
class StructuralAttributeIndexingMatrixTest {

    private enum Vis { PUBLIC, PRIVATE }

    private static Artifact widget(Map<String, Object> fields) {
        Evidence evidence = new Evidence("p", "W.java", 1, 1, "n", "m", Confidence.EXACT);
        return new Artifact("widget.kind:w", "widget.kind", "root", "w", "w", "s", "t",
                "W.java:L1", fields, "p", "gen-1", List.of(evidence));
    }

    private static Map<String, List<StructuralAttribute>> projection(StructuralAttribute... attrs) {
        return Map.of("widget.kind", List.of(attrs));
    }

    private static StructuralAttribute single(String key) {
        return new StructuralAttribute("widget.kind", key, Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT);
    }

    private static StructuralAttribute multi(String key) {
        return new StructuralAttribute("widget.kind", key, Cardinality.MULTI, MatchStyle.GLOB, Confidence.EXACT);
    }

    @Test
    void multiWithDuplicateValuesIndexesEachOccurrence() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("tag", List.of("red", "red", "blue"));
        List<Diagnostic> diags = new ArrayList<>();
        Document doc = ArtifactSearchDocument.fromArtifact(widget(fields), "gen-1", projection(multi("tag")), diags::add);
        // Both 'red' occurrences are kept (a Lucene multi-valued field preserves duplicates in order).
        assertThat(doc.getValues(LuceneIndexSchema.attrField("tag"))).containsExactly("red", "red", "blue");
        assertThat(diags).isEmpty();
    }

    @Test
    void multiWithAnEmptyCollectionIndexesNoFieldAndNoDiagnostic() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("tag", List.of());
        List<Diagnostic> diags = new ArrayList<>();
        Document doc = ArtifactSearchDocument.fromArtifact(widget(fields), "gen-1", projection(multi("tag")), diags::add);
        assertThat(doc.getValues(LuceneIndexSchema.attrField("tag"))).isEmpty();
        assertThat(diags).isEmpty();
    }

    @Test
    void multiSkipsNullElementsButKeepsTheScalarOnes() {
        Map<String, Object> fields = new LinkedHashMap<>();
        List<String> tags = new ArrayList<>();
        tags.add("red");
        tags.add(null);
        tags.add("blue");
        fields.put("tag", tags);
        List<Diagnostic> diags = new ArrayList<>();
        Document doc = ArtifactSearchDocument.fromArtifact(widget(fields), "gen-1", projection(multi("tag")), diags::add);
        // A null element is skipped silently (not a non-scalar value); the two scalars index.
        assertThat(doc.getValues(LuceneIndexSchema.attrField("tag"))).containsExactly("red", "blue");
        assertThat(diags).isEmpty();
    }

    @Test
    void enumScalarStringifiesViaName() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("visibility", Vis.PUBLIC);
        Document doc = ArtifactSearchDocument.fromArtifact(widget(fields), "gen-1",
                projection(single("visibility")), d -> { });
        assertThat(doc.getValues(LuceneIndexSchema.attrField("visibility"))).containsExactly("PUBLIC");
    }

    @Test
    void multiDeclaredButScalarValuedIndexesAsASingleTokenWithoutDiagnostic() {
        // The attribute is declared MULTI but the producer set a plain scalar (not a Collection). The
        // loop's else-if isScalar branch indexes it as one token (no abort, no diagnostic).
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("tag", "lonely");
        List<Diagnostic> diags = new ArrayList<>();
        Document doc = ArtifactSearchDocument.fromArtifact(widget(fields), "gen-1", projection(multi("tag")), diags::add);
        assertThat(doc.getValues(LuceneIndexSchema.attrField("tag"))).containsExactly("lonely");
        assertThat(diags).isEmpty();
    }

    @Test
    void listOfListValueIsNonScalarSkippedWithExactlyOneDiagnostic() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("tag", List.of(List.of("nested")));
        List<Diagnostic> diags = new ArrayList<>();
        Document doc = ArtifactSearchDocument.fromArtifact(widget(fields), "gen-1", projection(multi("tag")), diags::add);
        assertThat(doc.getValues(LuceneIndexSchema.attrField("tag"))).isEmpty();
        assertThat(diags).hasSize(1);
        assertThat(diags.get(0).code()).isEqualTo(StructuralSearchDiagnosticCodes.NON_SCALAR_ATTRIBUTE);
        assertThat(diags.get(0).details()).containsEntry("attribute", "tag");
    }

    @Test
    void singleMapValueIsNonScalarSkippedWithDiagnostic() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("label", Map.of("k", "v"));
        List<Diagnostic> diags = new ArrayList<>();
        Document doc = ArtifactSearchDocument.fromArtifact(widget(fields), "gen-1", projection(single("label")), diags::add);
        assertThat(doc.getValues(LuceneIndexSchema.attrField("label"))).isEmpty();
        assertThat(diags).hasSize(1);
        assertThat(diags.get(0).code()).isEqualTo(StructuralSearchDiagnosticCodes.NON_SCALAR_ATTRIBUTE);
    }

    @Test
    void blankScalarValueIsSkipped() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("label", "   ");
        List<Diagnostic> diags = new ArrayList<>();
        Document doc = ArtifactSearchDocument.fromArtifact(widget(fields), "gen-1", projection(single("label")), diags::add);
        // A blank token is not indexed (would never be queryable) and is not a non-scalar diagnostic.
        assertThat(doc.getValues(LuceneIndexSchema.attrField("label"))).isEmpty();
        assertThat(diags).isEmpty();
    }

    @Test
    void declaredButAbsentAttributeYieldsNoFieldAndNoDiagnostic() {
        // 'label' is declared but the artifact carries no such field/component -> resolveValue null -> skip.
        Document doc = ArtifactSearchDocument.fromArtifact(widget(new LinkedHashMap<>()), "gen-1",
                projection(single("label")), d -> { throw new AssertionError("no diagnostic expected"); });
        assertThat(doc.getValues(LuceneIndexSchema.attrField("label"))).isEmpty();
    }

    @Test
    void firstNonScalarMultiElementTaintsTheWholeAttributeAndStopsIndexingIt() {
        // A scalar before a non-scalar element: the non-scalar taints the attribute; per the contract the
        // loop emits one diagnostic and skips the REST of that attribute -> the leading scalar that was
        // already added remains, but nothing after the non-scalar is indexed.
        Map<String, Object> fields = new LinkedHashMap<>();
        List<Object> tags = new ArrayList<>();
        tags.add("ok");
        tags.add(Map.of("bad", "shape"));
        tags.add("never");
        fields.put("tag", tags);
        List<Diagnostic> diags = new ArrayList<>();
        Document doc = ArtifactSearchDocument.fromArtifact(widget(fields), "gen-1", projection(multi("tag")), diags::add);
        assertThat(doc.getValues(LuceneIndexSchema.attrField("tag"))).containsExactly("ok");
        assertThat(diags).hasSize(1);
        assertThat(diags.get(0).code()).isEqualTo(StructuralSearchDiagnosticCodes.NON_SCALAR_ATTRIBUTE);
    }
}
