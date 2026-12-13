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
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 (T012, G3) — index a fixture through the PRODUCTION {@code fromArtifact} + projection, then
 * compile a single-leaf predicate through the PRODUCTION {@link StructuralQueryCompiler} + the normative
 * {@code attrField} helper, and assert the query matches the indexed artifact (no one-off smoke helper).
 */
class StructuralIndexSmokeTest {

    private static final Map<String, List<StructuralAttribute>> PROJECTION = Map.of(
            "java.method", List.of(
                    new StructuralAttribute("java.method", "containingType",
                            Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT),
                    new StructuralAttribute("java.method", "parameterTypes",
                            Cardinality.MULTI, MatchStyle.GLOB, Confidence.EXACT)));

    private static Artifact method() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("containingType", "org.openmrs.api.PatientService");
        fields.put("parameterTypes", List.of("org.openmrs.Patient", "java.lang.String"));
        Evidence evidence = new Evidence("java-source", "Service.java", 10, 12, "savePatient", "m", Confidence.EXACT);
        return new Artifact("java.method:Svc#savePatient(org.openmrs.Patient)", "java.method", "root",
                "savePatient", "Svc#savePatient(org.openmrs.Patient)", "summary", "text", "Service.java:L10",
                fields, "java-source", "gen-1", List.of(evidence));
    }

    private long hits(Directory directory, Query query) throws IOException {
        try (DirectoryReader reader = DirectoryReader.open(directory)) {
            IndexSearcher searcher = new IndexSearcher(reader);
            TopDocs docs = searcher.search(query, 10);
            return docs.totalHits.value();
        }
    }

    @Test
    void compiledLeafMatchesTheIndexedAttribute() throws IOException {
        try (Directory directory = new ByteBuffersDirectory()) {
            try (IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig())) {
                writer.addDocument(ArtifactSearchDocument.fromArtifact(method(), "gen-1", PROJECTION, d -> { }));
                writer.commit();
            }

            // Exact-term leaf on a MULTI attr (any-match): the method has a Patient parameter.
            assertThat(hits(directory,
                    StructuralQueryCompiler.compileLeaf("parameterTypes", "org.openmrs.Patient"))).isEqualTo(1);
            // Glob leaf on a SINGLE attr.
            assertThat(hits(directory,
                    StructuralQueryCompiler.compileLeaf("containingType", "org.openmrs.api.*"))).isEqualTo(1);
            // kind leaf.
            assertThat(hits(directory,
                    StructuralQueryCompiler.compileLeaf("kind", "java.method"))).isEqualTo(1);
            // A non-matching value yields zero.
            assertThat(hits(directory,
                    StructuralQueryCompiler.compileLeaf("parameterTypes", "org.openmrs.Concept"))).isZero();
        }
    }

    @Test
    void compileLeafProducesWildcardForGlobAndTermForLiteral() {
        Query glob = StructuralQueryCompiler.compileLeaf("containingType", "org.openmrs.api.*");
        assertThat(glob).isInstanceOf(org.apache.lucene.search.WildcardQuery.class);

        Query literal = StructuralQueryCompiler.compileLeaf("containingType", "org.openmrs.api.PatientService");
        assertThat(literal).isInstanceOf(TermQuery.class);
        assertThat(((TermQuery) literal).getTerm())
                .isEqualTo(new Term(LuceneIndexSchema.attrField("containingType"), "org.openmrs.api.PatientService"));
    }

    @Test
    void kindLeafCompilesToTermOnTheKindField() {
        Query kind = StructuralQueryCompiler.compileLeaf("kind", "java.method");
        assertThat(kind).isInstanceOf(TermQuery.class);
        assertThat(((TermQuery) kind).getTerm()).isEqualTo(new Term(LuceneIndexSchema.KIND, "java.method"));
    }
}
