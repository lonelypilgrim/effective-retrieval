package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 272 (T011) — attr.<key> save->load round-trip and the VERSION "2" gate. */
class AttrFieldRoundTripTest {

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
        return new Artifact("java.method:Svc#m(org.openmrs.Patient)", "java.method", "root", "m",
                "Svc#m(org.openmrs.Patient)", "summary", "text", "Service.java:L10", fields,
                "java-source", "gen-1", List.of(evidence));
    }

    @Test
    void storedCopyPreservesSingleAndMultiAttrFields() {
        Document indexed = ArtifactSearchDocument.fromArtifact(method(), "gen-1", PROJECTION, d -> { });
        Document copy = ArtifactSearchDocument.fromStoredFields(indexed);

        assertThat(copy.getValues(LuceneIndexSchema.attrField("containingType")))
                .containsExactly("org.openmrs.api.PatientService");
        assertThat(copy.getValues(LuceneIndexSchema.attrField("parameterTypes")))
                .containsExactly("org.openmrs.Patient", "java.lang.String");
    }

    @Test
    void attrFieldsSurviveAWriteReadCycle() throws IOException {
        try (Directory directory = new ByteBuffersDirectory()) {
            try (IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig())) {
                writer.addDocument(ArtifactSearchDocument.fromArtifact(method(), "gen-1", PROJECTION, d -> { }));
                writer.commit();
            }
            try (DirectoryReader reader = DirectoryReader.open(directory)) {
                Document stored = reader.storedFields().document(0);
                assertThat(stored.getValues(LuceneIndexSchema.attrField("parameterTypes")))
                        .containsExactly("org.openmrs.Patient", "java.lang.String");
            }
        }
    }

    @Test
    void schemaVersionIsNine() {
        // Feature 272 bumped "1" -> "2" (generic attr.* fields). Feature 338 bumped "2" -> "3"
        // (evidencePrecision). Feature 343 bumped "3" -> "4" (the calls-facet keys invocationForm /
        // targetResolution, which the flagship walks now filter on by default). Feature 344 bumped
        // "4" -> "5" (spring-beans newly mints spring.http.invokes, so unchanged CLIENT files must be
        // re-visited or their links never appear). Feature 351 bumped "5" -> "6" for a DIFFERENT
        // reason than its four predecessors: nothing new is declared and every stored value is
        // byte-identical, so ArtifactContentFingerprint would classify every artifact unchanged and no
        // incremental run would ever revisit a document. What changed is the ANALYSIS of three
        // existing fields, so an un-bumped index would keep serving stock-analyzed terms to a query
        // side asking for chain terms -- two vocabularies that never meet, which is the exact defect
        // 351 exists to remove, re-entered from the upgrade path. Feature 367 bumped "6" -> "7"
        // (spring.http.invokes widened its target population from the spring.endpoint kind literal to
        // any artifact carrying urlPatterns; no ARTIFACT changed, so ArtifactContentFingerprint would
        // never revisit a client file and the new links would never be minted on an existing index). Feature 472
        // bumped "7" -> "8" (the stored-only literalText field; no artifact changed, so an un-bumped index
        // would hold it only on files edited since the upgrade). Feature 522 bumped "8" -> "9" (spring-beans
        // newly mints feign.http.invokes; links, no artifact -- the 344/367 shape).
        // Each bump is deliberate and each REQUIRES A RE-INDEX: validateSupported
        // rejects any commit whose stored version is not this constant, and the indexing planner turns
        // that same mismatch into an automatic fullRebuild("index_schema_mismatch"). This pin exists so
        // the bump is a decision rather than a side effect -- if you are here because this line went
        // red, confirm you MEANT to invalidate every existing index on disk.
        assertThat(LuceneIndexSchema.VERSION).isEqualTo("9");
    }

    /**
     * Feature 343 (SC-008): an index committed at the PREVIOUS shipped version {@code "3"} is rejected, so
     * a corpus whose {@code calls} links predate the facet mint cannot be served as if it carried them. The
     * rejection is what {@code IncrementalIndexingPlan} turns into an automatic
     * {@code fullRebuild("index_schema_mismatch")} — no {@code --force}. Same shape as the version-one case
     * below; the point of pinning "3" specifically is that "3" is the version every existing on-disk index
     * in the wild carries right now.
     */
    @Test
    void validateSupportedRejectsAPreviousShippedVersionThreeIndex(@TempDir Path workspace) throws IOException {
        try (Directory directory = new ByteBuffersDirectory()) {
            try (IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig())) {
                writer.setLiveCommitData(Map.of(LuceneIndexSchema.COMMIT_SCHEMA_VERSION, "3").entrySet());
                writer.commit();
            }
            assertThatThrownBy(() -> LuceneIndexSchema.validateSupported(directory, workspace, TokenizationMode.DEFAULT))
                    .isInstanceOf(LuceneArtifactSearchException.class)
                    .hasMessageContaining("Unsupported")
                    .hasMessageContaining("3");
        }
    }

    @Test
    void validateSupportedRejectsAVersionOneIndex(@TempDir Path workspace) throws IOException {
        try (Directory directory = new ByteBuffersDirectory()) {
            try (IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig())) {
                writer.setLiveCommitData(Map.of(LuceneIndexSchema.COMMIT_SCHEMA_VERSION, "1").entrySet());
                writer.commit();
            }
            assertThatThrownBy(() -> LuceneIndexSchema.validateSupported(directory, workspace, TokenizationMode.DEFAULT))
                    .isInstanceOf(LuceneArtifactSearchException.class)
                    .hasMessageContaining("Unsupported")
                    .hasMessageContaining("1");
        }
    }
}
