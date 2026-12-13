package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.lucene.document.Document;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 — the {@code attr.<key>} fields survive the SAVE->LOAD copy as QUERYABLE keyword fields
 * (not merely present), and the generic prefix-driven {@code fromStoredFields} copy preserves DUPLICATE
 * multi-values and is itself idempotent (a second copy is byte-stable). Distinct from
 * {@code AttrFieldRoundTripTest}, which asserts value PRESENCE after one copy but not re-query, duplicate
 * preservation, or copy idempotency. Each test asserts an exact value list.
 */
class AttrFieldReloadSearchTest {

    private static final Map<String, List<StructuralAttribute>> PROJECTION = Map.of(
            "java.method", List.of(
                    new StructuralAttribute("java.method", "containingType",
                            Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT),
                    new StructuralAttribute("java.method", "parameterTypes",
                            Cardinality.MULTI, MatchStyle.GLOB, Confidence.EXACT)));

    private static Artifact method(List<String> params) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("containingType", "org.acme.Svc");
        fields.put("parameterTypes", params);
        Evidence evidence = new Evidence("java-source", "Svc.java", 1, 2, "m", "m", Confidence.EXACT);
        return new Artifact("java.method:org.acme.Svc#m", "java.method", "root", "m",
                "org.acme.Svc#m", "summary", "text", "Svc.java:L1", fields, "java-source", "gen-1",
                List.of(evidence));
    }

    @Test
    void duplicateMultiValuesArePreservedAcrossTheStoredCopy() {
        // Two identical parameter types -> both copied (multi-valued field keeps duplicates in order).
        Document indexed = ArtifactSearchDocument.fromArtifact(
                method(List.of("java.lang.String", "java.lang.String", "int")), "gen-1", PROJECTION, d -> { });
        Document copy = ArtifactSearchDocument.fromStoredFields(indexed);
        assertThat(copy.getValues(LuceneIndexSchema.attrField("parameterTypes")))
                .containsExactly("java.lang.String", "java.lang.String", "int");
    }

    @Test
    void aSecondCopyIsByteStableForTheAttrFields() {
        Document indexed = ArtifactSearchDocument.fromArtifact(
                method(List.of("org.acme.Patient", "java.lang.String")), "gen-1", PROJECTION, d -> { });
        Document copy1 = ArtifactSearchDocument.fromStoredFields(indexed);
        Document copy2 = ArtifactSearchDocument.fromStoredFields(copy1);
        // Idempotent: copy-of-copy carries the identical attr values in the identical order.
        assertThat(copy2.getValues(LuceneIndexSchema.attrField("parameterTypes")))
                .containsExactly("org.acme.Patient", "java.lang.String");
        assertThat(copy2.getValues(LuceneIndexSchema.attrField("containingType")))
                .containsExactly("org.acme.Svc");
    }

    @Test
    void compiledQueryMatchesTheReloadedDocumentInAFreshIndex() throws IOException {
        // Index the STORED-COPY document (the save->load shape) and prove the compiled leaf still matches.
        Document indexed = ArtifactSearchDocument.fromArtifact(
                method(List.of("org.acme.Patient", "java.lang.String")), "gen-1", PROJECTION, d -> { });
        Document reloaded = ArtifactSearchDocument.fromStoredFields(indexed);

        try (org.apache.lucene.store.Directory directory = new org.apache.lucene.store.ByteBuffersDirectory()) {
            try (org.apache.lucene.index.IndexWriter writer = new org.apache.lucene.index.IndexWriter(
                    directory, new org.apache.lucene.index.IndexWriterConfig())) {
                writer.addDocument(reloaded);
                writer.commit();
            }
            try (org.apache.lucene.index.DirectoryReader reader =
                         org.apache.lucene.index.DirectoryReader.open(directory)) {
                org.apache.lucene.search.IndexSearcher searcher = new org.apache.lucene.search.IndexSearcher(reader);
                // An any-match MULTI term query on the reloaded parameterTypes field.
                long patientHits = searcher.search(
                        StructuralQueryCompiler.compileLeaf("parameterTypes", "org.acme.Patient"), 10)
                        .totalHits.value();
                assertThat(patientHits).isEqualTo(1);
                // A glob on the reloaded SINGLE field.
                long svcHits = searcher.search(
                        StructuralQueryCompiler.compileLeaf("containingType", "org.acme.*"), 10)
                        .totalHits.value();
                assertThat(svcHits).isEqualTo(1);
                // A non-matching value yields zero on the reloaded document.
                long missHits = searcher.search(
                        StructuralQueryCompiler.compileLeaf("parameterTypes", "org.acme.Concept"), 10)
                        .totalHits.value();
                assertThat(missHits).isZero();
            }
        }
    }
}
