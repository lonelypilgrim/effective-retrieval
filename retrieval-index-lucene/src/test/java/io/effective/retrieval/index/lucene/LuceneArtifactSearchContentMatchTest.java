package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 144 (T007): the deterministic {@link MatchPhase#CONTENT} structured-content match phase in
 * {@link LuceneArtifactSearch}. Generic fixtures (a Liquibase-shaped changeset kind, but no plugin
 * dependency). Covers band/score/evidence-basis/confidence, ranking vs BM25, per-whitespace-token
 * matching (I1), whole-token-only negatives (FR-003), multi-value counts, save->load round-trip, and
 * the D3 GRAPH-phase non-emission guard.
 */
class LuceneArtifactSearchContentMatchTest {

    private static final Set<MatchPhase> ALLOWED_PHASES =
            Set.of(MatchPhase.EXACT, MatchPhase.PROBE, MatchPhase.CONTENT, MatchPhase.BM25);

    /** A changeset-shaped artifact whose created-table names are published as content tokens. */
    private static Artifact changeset(String id, List<String> createdTables) {
        String searchable = "alice 1 db/changelog.xml " + String.join(" ", createdTables);
        Evidence evidence = new Evidence("liquibase", "db/changelog.xml", 3, 3, "changeSet",
                "Liquibase changeSet", Confidence.EXACT);
        return new Artifact(id, "liquibase.changeset", "root", "alice:1", "db/changelog.xml::alice:1",
                "summary", searchable, "db/changelog.xml:L3",
                Map.of(SearchContentTokens.FIELD, createdTables), "liquibase", "generation-144",
                List.of(evidence));
    }

    private static LuceneArtifactSearch indexed() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                changeset("liquibase.changeset:c1", List.of("global_property", "person")),
                changeset("liquibase.changeset:c2", List.of("person", "person_name")),
                changeset("liquibase.changeset:c3", List.of("concept_class")),
                // BM25-only: mentions global_property in PROSE text only; name/qualifiedName are
                // unrelated (so no probe/domain-core match), declares NO content tokens.
                artifact("java.class:com.example.AuditTrailListener", "java.class", "orders",
                        "AuditTrailListener", "com.example.AuditTrailListener",
                        "migrates the global_property column during upgrade",
                        "src/main/java/AuditTrailListener.java:L1-L9")));
        return search;
    }

    private static List<RankedResult> search(LuceneArtifactSearch s, String query) {
        return s.search(query, null, null, DEFAULT_CONTROLS);
    }

    @Test
    void wholeTokenContentMatchIsDeterministicBandWithEvidenceBasisAndStoredConfidence() {
        List<RankedResult> results = search(indexed(), "global_property");

        RankedResult content = results.stream()
                .filter(r -> r.artifactId().equals("liquibase.changeset:c1")).findFirst().orElseThrow();
        assertThat(content.matchPhase()).isEqualTo(MatchPhase.CONTENT);
        assertThat(content.score()).isEqualTo(1.0);
        assertThat(content.matchedFields()).containsExactly("contentToken");
        assertThat(content.matchedTokens()).containsExactly("global_property");
        assertThat(content.confidence()).isEqualTo(Confidence.EXACT); // reused stored band, not invented/capped
        assertThat(content.explanation()).isEqualTo("Deterministic structured-content token match");
    }

    @Test
    void contentMatchRanksAboveBm25LexicalMatchOfSameQuery() {
        List<RankedResult> results = search(indexed(), "global_property");

        RankedResult content = results.stream()
                .filter(r -> r.matchPhase() == MatchPhase.CONTENT).findFirst().orElseThrow();
        RankedResult bm25 = results.stream()
                .filter(r -> r.artifactId().equals("java.class:com.example.AuditTrailListener"))
                .findFirst().orElseThrow();
        assertThat(bm25.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(results.indexOf(content)).isLessThan(results.indexOf(bm25));
        assertThat(content.rank()).isLessThan(bm25.rank());
    }

    @Test
    void spacedQueryMatchesPerWhitespaceTokenNotTheFullString() {
        LuceneArtifactSearch search = indexed();

        // "global property" (space) → tokens [global, property]; neither equals the value "global_property".
        assertThat(search(search, "global property"))
                .noneMatch(r -> r.matchPhase() == MatchPhase.CONTENT);

        // A spaced query whose token equals a content value DOES match on that token.
        List<RankedResult> matched = search(search, "create person_name");
        assertThat(matched).anySatisfy(r -> {
            assertThat(r.artifactId()).isEqualTo("liquibase.changeset:c2");
            assertThat(r.matchPhase()).isEqualTo(MatchPhase.CONTENT);
        });
    }

    @Test
    void substringAndSupersetTokensAreNotPromotedToContentBand() {
        LuceneArtifactSearch search = indexed();

        // "concept" is a substring of the content value "concept_class" — must NOT content-match c3.
        assertThat(search(search, "concept"))
                .noneMatch(r -> r.matchPhase() == MatchPhase.CONTENT);
        // superset
        assertThat(search(search, "concept_class_extra"))
                .noneMatch(r -> r.matchPhase() == MatchPhase.CONTENT);
        // and the exact whole token DOES match.
        assertThat(search(search, "concept_class"))
                .anySatisfy(r -> {
                    assertThat(r.artifactId()).isEqualTo("liquibase.changeset:c3");
                    assertThat(r.matchPhase()).isEqualTo(MatchPhase.CONTENT);
                });
    }

    @Test
    void multiValuedContentMatchesExactlyTheArtifactsDeclaringThatValue() {
        LuceneArtifactSearch search = indexed();

        // person_name: only c2 declares it.
        assertThat(search(search, "person_name").stream()
                .filter(r -> r.matchPhase() == MatchPhase.CONTENT).map(RankedResult::artifactId))
                .containsExactly("liquibase.changeset:c2");

        // person: both c1 and c2 declare it.
        assertThat(search(search, "person").stream()
                .filter(r -> r.matchPhase() == MatchPhase.CONTENT).map(RankedResult::artifactId))
                .containsExactlyInAnyOrder("liquibase.changeset:c1", "liquibase.changeset:c2");
    }

    @Test
    void contentMatchSurvivesSaveAndLoadWithAllValues(@TempDir Path workspace) {
        LuceneArtifactSearch search = indexed();
        search.save(workspace);

        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(workspace);

        assertThat(search(reloaded, "global_property").stream()
                .filter(r -> r.matchPhase() == MatchPhase.CONTENT).map(RankedResult::artifactId))
                .containsExactly("liquibase.changeset:c1");
        assertThat(search(reloaded, "person_name").stream()
                .filter(r -> r.matchPhase() == MatchPhase.CONTENT).map(RankedResult::artifactId))
                .containsExactly("liquibase.changeset:c2");
    }

    @Test
    void searchNeverEmitsAGraphOrUnknownPhase() {
        LuceneArtifactSearch search = indexed();
        for (String query : List.of("global_property", "person", "concept", "global property",
                "person_name", "AuditTrailListener", "nope_nope")) {
            assertThat(search(search, query))
                    .allSatisfy(r -> assertThat(ALLOWED_PHASES).contains(r.matchPhase()));
        }
    }

    @Test
    void deterministicByteIdenticalOrderingAcrossRepeatedCalls() {
        LuceneArtifactSearch search = indexed();
        List<String> first = search(search, "person").stream().map(RankedResult::artifactId).toList();
        List<String> second = search(search, "person").stream().map(RankedResult::artifactId).toList();
        assertThat(second).isEqualTo(first);
    }
}
