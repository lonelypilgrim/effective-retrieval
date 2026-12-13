package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.apache.lucene.document.Document;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 144 (T005): {@link ArtifactSearchDocument} indexes the plugin-declared
 * {@link SearchContentTokens#FIELD} list as a NORMALIZED multi-valued keyword field and round-trips
 * EVERY value through the save->load copy path (the I2 hazard: a List must NOT collapse to "[a, b]").
 */
class ArtifactSearchDocumentContentTokenTest {

    private static final String FIELD = LuceneIndexSchema.CONTENT_TOKEN_NORMALIZED;

    private static Artifact changeset(String id, List<String> contentTokens) {
        Evidence evidence = new Evidence("liquibase", "db/changelog.xml", 3, 3,
                "changeSet", "Liquibase changeSet", Confidence.EXACT);
        Map<String, Object> fields = contentTokens == null
                ? Map.of()
                : Map.of(SearchContentTokens.FIELD, contentTokens);
        return new Artifact(id, "liquibase.changeset", "root", "alice:1", "db/changelog.xml::alice:1",
                "summary", "alice 1 db/changelog.xml", "db/changelog.xml:L3", fields, "liquibase",
                "generation-144", List.of(evidence));
    }

    @Test
    void indexesEachContentValueNormalizedAndMultiValued() {
        Document doc = ArtifactSearchDocument.fromArtifact(
                changeset("liquibase.changeset:c1", List.of("Global_Property", "person_name")));

        // Normalized (lowercased, underscore preserved) and one field instance per value, in order.
        assertThat(doc.getValues(FIELD)).containsExactly("global_property", "person_name");
    }

    @Test
    void roundTripsAllValuesThroughStoredCopyWithoutCollapsing() {
        Document indexed = ArtifactSearchDocument.fromArtifact(
                changeset("liquibase.changeset:c2", List.of("Global_Property", "person_name", "concept")));

        Document copy = ArtifactSearchDocument.fromStoredFields(indexed);

        // The save->load copy path (fromStoredFields) preserves EVERY value — no "[a, b]" collapse, no drop.
        assertThat(copy.getValues(FIELD)).containsExactly("global_property", "person_name", "concept");
    }

    @Test
    void absentContentFieldYieldsNoTokens() {
        Document doc = ArtifactSearchDocument.fromArtifact(changeset("liquibase.changeset:c3", null));

        assertThat(doc.getValues(FIELD)).isEmpty();
    }

    @Test
    void nullAndBlankContentValuesAreSkippedNoEmptyToken() {
        Document doc = ArtifactSearchDocument.fromArtifact(
                changeset("liquibase.changeset:c4", Arrays.asList("ok", "", null, "   ", "Keep_Me")));

        assertThat(doc.getValues(FIELD)).containsExactly("ok", "keep_me");
    }

    @Test
    void nonListContentValueIsIgnored() {
        Artifact artifact = new Artifact("liquibase.changeset:c5", "liquibase.changeset", "root",
                "alice:1", "q", "summary", "text", "db/x.xml:L1",
                Map.of(SearchContentTokens.FIELD, "not-a-list"), "liquibase", "generation-144",
                List.of(new Evidence("liquibase", "db/x.xml", 1, 1, "r", "x", Confidence.EXACT)));

        assertThat(ArtifactSearchDocument.fromArtifact(artifact).getValues(FIELD)).isEmpty();
    }
}
