package io.effective.retrieval.plugin.liquibase;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ContentSourceStatus;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 148: Liquibase owns generated-snapshot classification and publishes a generic source status. */
class LiquibaseChangesetArtifactFactorySourceStatusTest {

    @Test
    void generatedSnapshotSignalsPublishGeneratedSourceStatus() {
        ParsedChangelog.ParsedChangeSet generatedByPath = changeSet(
                "alice",
                "create-concept-class",
                "api/src/main/resources/org/openmrs/liquibase/snapshots/schema-only/liquibase-schema-only-2.7.x.xml");
        ParsedChangelog.ParsedChangeSet generatedByAuthor = changeSet(
                "Wikum Weerakutti (generated)",
                "create-concept-class",
                "api/src/main/resources/org/openmrs/liquibase/changelog.xml");

        assertThat(sourceStatus(generatedByPath)).isEqualTo(ContentSourceStatus.GENERATED.name());
        assertThat(sourceStatus(generatedByAuthor)).isEqualTo(ContentSourceStatus.GENERATED.name());
    }

    @Test
    void ordinaryChangesetsPublishPrimarySourceStatus() {
        ParsedChangelog.ParsedChangeSet primary = changeSet(
                "alice",
                "create-concept-class",
                "api/src/main/resources/org/openmrs/liquibase/changelog.xml");

        assertThat(sourceStatus(primary)).isEqualTo(ContentSourceStatus.PRIMARY.name());
    }

    private static ParsedChangelog.ParsedChangeSet changeSet(String author, String id, String file) {
        return new ParsedChangelog.ParsedChangeSet(author, id, file, 12, List.of());
    }

    private static Object sourceStatus(ParsedChangelog.ParsedChangeSet changeSet) {
        Artifact artifact = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of("db.table:concept_class"), List.of(12), List.of("concept_class"), "gen-148");
        return artifact.fields().get(SearchContentTokens.SOURCE_STATUS_FIELD);
    }
}
