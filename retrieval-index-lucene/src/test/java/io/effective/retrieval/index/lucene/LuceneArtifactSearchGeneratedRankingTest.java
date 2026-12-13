package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContentMatchRole;
import io.effective.retrieval.core.api.model.ContentSourceStatus;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Feature 148: source-status ranking is generic and runs after feature-146 content role ordering. */
class LuceneArtifactSearchGeneratedRankingTest {

    @Test
    void primaryContentMatchesRankBeforeGeneratedMatchesWithinSameRole() {
        LuceneArtifactSearch search = indexOf(
                changeset("liquibase.changeset:a_generated_create", List.of("widget"), List.of(),
                        ContentSourceStatus.GENERATED),
                changeset("liquibase.changeset:z_primary_create", List.of("widget"), List.of(),
                        ContentSourceStatus.PRIMARY),
                changeset("liquibase.changeset:m_unspecified_create", List.of("widget"), List.of(), null));

        List<RankedResult> results = search(search, "widget");

        assertThat(results.stream().map(RankedResult::artifactId).toList()).containsExactly(
                "liquibase.changeset:z_primary_create",
                "liquibase.changeset:m_unspecified_create",
                "liquibase.changeset:a_generated_create");
        assertThat(byId(results, "liquibase.changeset:z_primary_create").contentMatch().sourceStatus())
                .isEqualTo(ContentSourceStatus.PRIMARY);
        assertThat(byId(results, "liquibase.changeset:m_unspecified_create").contentMatch().sourceStatus())
                .isEqualTo(ContentSourceStatus.UNSPECIFIED);
        assertThat(byId(results, "liquibase.changeset:a_generated_create").contentMatch().sourceStatus())
                .isEqualTo(ContentSourceStatus.GENERATED);
    }

    @Test
    void generatedDefiningResultStillRanksBeforePrimaryReference() {
        LuceneArtifactSearch search = indexOf(
                changeset("liquibase.changeset:z_primary_reference", List.of(), List.of("widget"),
                        ContentSourceStatus.PRIMARY),
                changeset("liquibase.changeset:a_generated_create", List.of("widget"), List.of(),
                        ContentSourceStatus.GENERATED));

        List<RankedResult> results = search(search, "widget");

        assertThat(results.stream().map(RankedResult::artifactId).toList()).containsExactly(
                "liquibase.changeset:a_generated_create",
                "liquibase.changeset:z_primary_reference");
        assertThat(results.get(0).contentMatch().role()).isEqualTo(ContentMatchRole.DEFINES);
        assertThat(results.get(0).contentMatch().sourceStatus()).isEqualTo(ContentSourceStatus.GENERATED);
        assertThat(results.get(1).contentMatch().role()).isEqualTo(ContentMatchRole.REFERENCES);
        assertThat(results.get(1).contentMatch().sourceStatus()).isEqualTo(ContentSourceStatus.PRIMARY);
    }

    @Test
    void generatedRowsAreDemotedNotDropped() {
        LuceneArtifactSearch search = indexOf(
                changeset("liquibase.changeset:a_generated_create", List.of("widget"), List.of(),
                        ContentSourceStatus.GENERATED),
                changeset("liquibase.changeset:b_generated_reference", List.of(), List.of("widget"),
                        ContentSourceStatus.GENERATED),
                changeset("liquibase.changeset:z_primary_create", List.of("widget"), List.of(),
                        ContentSourceStatus.PRIMARY));

        List<RankedResult> results = search(search, "widget");

        assertThat(results).allSatisfy(result -> {
            assertThat(result.matchPhase()).isEqualTo(MatchPhase.CONTENT);
            assertThat(result.confidence()).isEqualTo(Confidence.EXACT);
            assertThat(result.score()).isEqualTo(1.0);
        });
        assertThat(results.stream().map(RankedResult::artifactId).toList()).containsExactly(
                "liquibase.changeset:z_primary_create",
                "liquibase.changeset:a_generated_create",
                "liquibase.changeset:b_generated_reference");
        assertThat(results.stream().map(RankedResult::artifactId).toList()).containsExactlyInAnyOrder(
                "liquibase.changeset:a_generated_create",
                "liquibase.changeset:b_generated_reference",
                "liquibase.changeset:z_primary_create");
    }

    @Test
    void nonContentJavaResultsKeepExistingArtifactIdTiebreakingAndNoContentMatch() {
        LuceneArtifactSearch search = indexOf(
                javaClass("java.class:com.example.BetaWidget", "BetaWidget"),
                javaClass("java.class:com.example.AlphaWidget", "AlphaWidget"));

        List<RankedResult> results = search(search, "Widget");

        assertThat(results.stream().map(RankedResult::artifactId).toList()).containsExactly(
                "java.class:com.example.AlphaWidget",
                "java.class:com.example.BetaWidget");
        assertThat(results).allSatisfy(result -> assertThat(result.contentMatch()).isNull());
    }

    private static Artifact changeset(
            String id,
            List<String> created,
            List<String> referenced,
            ContentSourceStatus sourceStatus
    ) {
        List<String> union = new ArrayList<>(created);
        for (String value : referenced) {
            if (!union.contains(value)) {
                union.add(value);
            }
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        if (!union.isEmpty()) {
            fields.put(SearchContentTokens.FIELD, List.copyOf(union));
        }
        if (!created.isEmpty()) {
            fields.put(SearchContentTokens.DEFINING_FIELD, List.copyOf(created));
        }
        if (sourceStatus != null) {
            fields.put(SearchContentTokens.SOURCE_STATUS_FIELD, sourceStatus.name());
        }
        Evidence evidence = new Evidence("liquibase", "db/changelog.xml", 3, 3,
                "changeSet", "Liquibase changeSet", Confidence.EXACT);
        return new Artifact(id, "liquibase.changeset", "root", "alice:1", "db/changelog.xml::alice:1",
                "summary", "alice 1 db/changelog.xml " + String.join(" ", union), "db/changelog.xml:L3",
                fields, "liquibase", "generation-148", List.of(evidence));
    }

    private static LuceneArtifactSearch indexOf(Artifact... artifacts) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifacts));
        return search;
    }

    private static Artifact javaClass(String id, String name) {
        Evidence evidence = new Evidence("java-source", "src/" + name + ".java", 1, 1,
                "class " + name, "Java class", Confidence.EXACT);
        return new Artifact(id, "java.class", "root", name, "com.example." + name, "summary",
                name, "src/" + name + ".java:L1", Map.of(), "java-source", "generation-148",
                List.of(evidence));
    }

    private static List<RankedResult> search(LuceneArtifactSearch search, String query) {
        return search.search(query, null, null, DEFAULT_CONTROLS);
    }

    private static RankedResult byId(List<RankedResult> results, String id) {
        return results.stream().filter(r -> r.artifactId().equals(id)).findFirst().orElseThrow();
    }
}
