package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContentSourceStatus;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import java.util.List;
import java.util.Map;
import org.apache.lucene.document.Document;
import org.junit.jupiter.api.Test;

/** Feature 148: the generic plugin-published source status is stored and survives Lucene copy paths. */
class ArtifactSearchDocumentSourceStatusTest {

    @Test
    void indexesSourceStatusAsStoredKeyword() {
        Document doc = ArtifactSearchDocument.fromArtifact(
                changeset("liquibase.changeset:generated", ContentSourceStatus.GENERATED));

        assertThat(doc.get(LuceneIndexSchema.CONTENT_SOURCE_STATUS)).isEqualTo("GENERATED");
    }

    @Test
    void roundTripsSourceStatusThroughStoredCopy() {
        Document indexed = ArtifactSearchDocument.fromArtifact(
                changeset("liquibase.changeset:primary", ContentSourceStatus.PRIMARY));

        Document copy = ArtifactSearchDocument.fromStoredFields(indexed);

        assertThat(copy.get(LuceneIndexSchema.CONTENT_SOURCE_STATUS)).isEqualTo("PRIMARY");
    }

    @Test
    void absentSourceStatusYieldsNoStoredStatus() {
        Document doc = ArtifactSearchDocument.fromArtifact(changeset("liquibase.changeset:unspecified", null));

        assertThat(doc.get(LuceneIndexSchema.CONTENT_SOURCE_STATUS)).isNull();
    }

    private static Artifact changeset(String id, ContentSourceStatus status) {
        Evidence evidence = new Evidence("liquibase", "db/changelog.xml", 3, 3,
                "changeSet", "Liquibase changeSet", Confidence.EXACT);
        Map<String, Object> fields = status == null
                ? Map.of()
                : Map.of(SearchContentTokens.SOURCE_STATUS_FIELD, status.name());
        return new Artifact(id, "liquibase.changeset", "root", "alice:1", "db/changelog.xml::alice:1",
                "summary", "alice 1 db/changelog.xml", "db/changelog.xml:L3", fields, "liquibase",
                "generation-148", List.of(evidence));
    }
}
