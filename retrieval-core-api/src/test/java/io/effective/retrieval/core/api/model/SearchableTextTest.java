package io.effective.retrieval.core.api.model;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SearchableTextTest {

    @Test
    void emptyStoredTextStaysEmpty() {
        Artifact artifact = artifact("java.class:F", "");
        assertThat(SearchableText.indexed(artifact)).isEmpty();
    }

    @Test
    void customStoredTextIsKept() {
        Artifact artifact = artifact("java.class:F", "custom body tokens");
        assertThat(SearchableText.indexed(artifact)).isEqualTo("custom body tokens");
    }

    @Test
    void storedIdIsTreatedAsDeferredFlatten() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("visibility", "public");
        fields.put("nested", Map.of("b", "beta", "a", "alpha"));
        Artifact artifact = artifact("java.class:F", "java.class:F", fields);
        assertThat(SearchableText.indexed(artifact))
                .isEqualTo("java.class:F java.class F F public alpha beta");
    }

    /**
     * Feature 205's encounter-order contract for a nested sequenced map. Widened for feature 354
     * from two keys to eight, inserted in a non-alphabetical order: at two keys a hash-ordered map
     * agrees with encounter order half the time, so the case could pass against exactly the
     * representation it exists to reject.
     */
    @Test
    void linkedHashMapKeepsInsertionOrder() {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("zeta", "z1");
        nested.put("alpha", "a1");
        nested.put("mu", "m1");
        nested.put("beta", "b1");
        nested.put("omega", "o1");
        nested.put("delta", "d1");
        nested.put("kappa", "k1");
        nested.put("gamma", "g1");
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("nested", nested);
        assertThat(SearchableText.flatten("id", "kind", "n", "q", fields))
                .isEqualTo("id kind n q z1 a1 m1 b1 o1 d1 k1 g1");
    }

    /**
     * The same contract across {@code Artifact}'s own field copy — the branch feature 354 replaces.
     * Widened from two keys to eight for the reason above.
     */
    @Test
    void sequencedArtifactFieldsKeepInsertionOrderAfterCopy() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("zeta", "z1");
        fields.put("alpha", "a1");
        fields.put("mu", "m1");
        fields.put("beta", "b1");
        fields.put("omega", "o1");
        fields.put("delta", "d1");
        fields.put("kappa", "k1");
        fields.put("gamma", "g1");
        Artifact artifact = artifact("java.class:F", "java.class:F", fields);
        assertThat(SearchableText.indexed(artifact))
                .isEqualTo("java.class:F java.class F F z1 a1 m1 b1 o1 d1 k1 g1");
    }

    /**
     * The one order assertion a {@code Map.copyOf} sabotage falsifies DETERMINISTICALLY rather than
     * through the per-JVM {@code ImmutableCollections.SALT}. Both {@link Artifact#copyFields} and
     * {@link SearchableText#orderedValues} branch on {@code instanceof SequencedMap}; a field-map
     * representation that fails this test loses feature 205's flatten order on a path no other unit
     * test walks. Feature 354's kill criterion 2 rests on this case.
     */
    @Test
    void artifactFieldsFromASequencedMapAreThemselvesSequenced() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("zeta", "z1");
        fields.put("alpha", "a1");
        Artifact artifact = artifact("java.class:F", "java.class:F", fields);
        assertThat(artifact.fields()).isInstanceOf(SequencedMap.class);
        assertThat(artifact.fields().keySet()).containsExactly("zeta", "alpha");
    }

    @Test
    void roleFieldsAddedAfterExtractAreNotFlattened() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("visibility", "public");
        fields.put(ArchitecturalRole.FIELD, "service");
        fields.put(ArchitecturalRole.CLASSIFIER_FIELD, "default");
        Artifact artifact = artifact("java.class:F", "java.class:F", fields);
        assertThat(SearchableText.indexed(artifact))
                .isEqualTo("java.class:F java.class F F public")
                .doesNotContain("service");
    }

    @Test
    void orderlessMapValuesAreSortedByKey() {
        Map<String, Object> nested = new HashMap<>();
        nested.put("z", "zeta");
        nested.put("a", "alpha");
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("nested", nested);
        assertThat(SearchableText.flatten("id", "kind", "n", "q", fields))
                .isEqualTo("id kind n q alpha zeta");
    }

    private static Artifact artifact(String id, String searchableText) {
        return artifact(id, searchableText, Map.of());
    }

    private static Artifact artifact(String id, String searchableText, Map<String, Object> fields) {
        Evidence evidence = new Evidence("test", "src/F.java", 1, 1, "F", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "root", "F", "F", "summary", searchableText, "src/F.java",
                fields, "java-source", "artifacts-1", List.of(evidence));
    }

    @Test
    void everyPostExtractKeyFamilyIsStrippedNotJustRoleFields() {
        // C3 from the final review: the flatten moved to Lucene-write time, which is AFTER the
        // indexing path stamps duplicateOccurrenceCount on a dedup survivor and rewrites the version
        // band on a conflict survivor. Handling only the role keys meant a deduped artifact's BM25
        // text gained a token no pre-347 index had — silently, because the index still builds.
        java.util.Map<String, Object> extractTime = new java.util.LinkedHashMap<>();
        extractTime.put("visibility", "public");
        extractTime.put("packageName", "com.acme");

        java.util.Map<String, Object> afterIndexing = new java.util.LinkedHashMap<>(extractTime);
        afterIndexing.put(ArchitecturalRole.FIELD, "role.service");
        afterIndexing.put("duplicateOccurrenceCount", 3);
        afterIndexing.put("versionBand", "spring-6");
        afterIndexing.put("versionConfidence", "HEURISTIC");
        afterIndexing.put("frameworkDecisionId", "decision-1");

        String atExtract = SearchableText.flatten("id", "java.class", "A", "com.acme.A", extractTime);
        String atWrite = SearchableText.flatten("id", "java.class", "A", "com.acme.A", afterIndexing);

        assertThat(atWrite)
                .as("the text written at Lucene time must equal the text the extract-time flatten "
                        + "produced, for every family of key the indexing path adds afterwards")
                .isEqualTo(atExtract);
    }
}
