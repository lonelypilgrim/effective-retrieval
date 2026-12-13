package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContentMatchRole;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 146: defines-first ranking + defines/references relationship labelling of
 * {@link MatchPhase#CONTENT} results in {@link LuceneArtifactSearch}. Generic changeset-shaped fixtures
 * (no plugin dependency) that publish BOTH the content-token union ({@link SearchContentTokens#FIELD})
 * and the defining subset ({@link SearchContentTokens#DEFINING_FIELD}).
 */
class LuceneArtifactSearchContentRankingTest {

    /** A changeset that CREATES {@code created} and only REFERENCES {@code referenced}. */
    private static Artifact changeset(String id, List<String> created, List<String> referenced) {
        List<String> union = new ArrayList<>(created);
        for (String r : referenced) {
            if (!union.contains(r)) {
                union.add(r);
            }
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        if (!union.isEmpty()) {
            fields.put(SearchContentTokens.FIELD, List.copyOf(union));
        }
        if (!created.isEmpty()) {
            fields.put(SearchContentTokens.DEFINING_FIELD, List.copyOf(created));
        }
        Evidence ev = new Evidence("liquibase", "db/changelog.xml", 3, 3, "changeSet",
                "Liquibase changeSet", Confidence.EXACT);
        return new Artifact(id, "liquibase.changeset", "root", "alice:1", "db/changelog.xml::alice:1",
                "summary", "alice 1 db/changelog.xml " + String.join(" ", union), "db/changelog.xml:L3",
                fields, "liquibase", "generation-146", List.of(ev));
    }

    private static LuceneArtifactSearch indexOf(Artifact... artifacts) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifacts));
        return search;
    }

    private static List<RankedResult> search(LuceneArtifactSearch s, String query) {
        return s.search(query, null, null, DEFAULT_CONTROLS);
    }

    private static RankedResult byId(List<RankedResult> results, String id) {
        return results.stream().filter(r -> r.artifactId().equals(id)).findFirst().orElseThrow();
    }

    // ── US1: defining changeset surfaces first, labelled ──────────────────────────────────────────

    @Test
    void definingChangesetRanksFirstAndIsLabelledDefinesAboveReferences() {
        // The creator has a deliberately HIGH artifactId (zzz) to prove the role key beats the artifactId tiebreak.
        LuceneArtifactSearch search = indexOf(
                changeset("liquibase.changeset:zzz_create", List.of("widget"), List.of()),
                changeset("liquibase.changeset:a_alter1", List.of(), List.of("widget")),
                changeset("liquibase.changeset:a_alter2", List.of(), List.of("widget")),
                changeset("liquibase.changeset:a_alter3", List.of(), List.of("widget")));

        List<RankedResult> results = search(search, "widget");
        List<String> order = results.stream().map(RankedResult::artifactId).toList();
        assertThat(order).containsExactly(
                "liquibase.changeset:zzz_create",  // DEFINES first despite the highest artifactId
                "liquibase.changeset:a_alter1",    // REFERENCES, then artifactId ascending
                "liquibase.changeset:a_alter2",
                "liquibase.changeset:a_alter3");

        RankedResult creator = byId(results, "liquibase.changeset:zzz_create");
        assertThat(creator.rank()).isEqualTo(1);
        assertThat(creator.contentMatch().role()).isEqualTo(ContentMatchRole.DEFINES);
        assertThat(creator.contentMatch().matchedTable()).isEqualTo("widget");
        for (String alterId : List.of("liquibase.changeset:a_alter1", "liquibase.changeset:a_alter2",
                "liquibase.changeset:a_alter3")) {
            assertThat(byId(results, alterId).contentMatch().role()).isEqualTo(ContentMatchRole.REFERENCES);
        }
    }

    @Test
    void labellingAndReorderDoNotChangeBandScoreOrConfidence() {
        LuceneArtifactSearch search = indexOf(
                changeset("liquibase.changeset:zzz_create", List.of("widget"), List.of()),
                changeset("liquibase.changeset:a_alter1", List.of(), List.of("widget")));

        for (RankedResult r : search(search, "widget")) {
            assertThat(r.matchPhase()).isEqualTo(MatchPhase.CONTENT);
            assertThat(r.confidence()).isEqualTo(Confidence.EXACT);
            assertThat(r.score()).isEqualTo(1.0);
        }
    }

    @Test
    void multipleDefiningChangesetsAllRankAboveReferencesOrderedByArtifactId() {
        LuceneArtifactSearch search = indexOf(
                changeset("liquibase.changeset:zzz_create", List.of("widget"), List.of()),
                changeset("liquibase.changeset:mmm_create", List.of("widget"), List.of()),
                changeset("liquibase.changeset:a_alter1", List.of(), List.of("widget")));

        assertThat(search(search, "widget").stream().map(RankedResult::artifactId).toList())
                .containsExactly(
                        "liquibase.changeset:mmm_create",  // both DEFINES, ordered by artifactId mmm < zzz
                        "liquibase.changeset:zzz_create",
                        "liquibase.changeset:a_alter1");
    }

    @Test
    void noDefiningChangesetYieldsAllReferencesOrderedByArtifactIdNoSyntheticDefines() {
        LuceneArtifactSearch search = indexOf(
                changeset("liquibase.changeset:g_b", List.of(), List.of("gadget")),
                changeset("liquibase.changeset:g_a", List.of(), List.of("gadget")));

        List<RankedResult> results = search(search, "gadget");
        assertThat(results.stream().map(RankedResult::artifactId).toList())
                .containsExactly("liquibase.changeset:g_a", "liquibase.changeset:g_b");
        assertThat(results).allSatisfy(r ->
                assertThat(r.contentMatch().role()).isEqualTo(ContentMatchRole.REFERENCES));
    }

    // ── T011a: EXACT+CONTENT same artifact collapses to EXACT (role not attached to a non-CONTENT win) ─

    @Test
    void artifactMatchingExactAndContentCollapsesToExactWithNullContentMatch() {
        // This artifact's NAME equals the query (EXACT) AND it publishes the query as a content token (CONTENT).
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(SearchContentTokens.FIELD, List.of("widget"));
        fields.put(SearchContentTokens.DEFINING_FIELD, List.of("widget"));
        Evidence ev = new Evidence("test", "db/x.xml", 1, 1, "x", "fixture", Confidence.EXACT);
        Artifact dual = new Artifact("liquibase.changeset:dual", "liquibase.changeset", "root",
                "widget", "widget", "summary", "widget", "db/x.xml:L1", fields, "test", "generation-146",
                List.of(ev));
        LuceneArtifactSearch search = indexOf(dual);

        RankedResult result = byId(search(search, "widget"), "liquibase.changeset:dual");
        // A non-CONTENT phase (EXACT/PROBE, both order < CONTENT) wins the collapse...
        assertThat(result.matchPhase()).isIn(MatchPhase.EXACT, MatchPhase.PROBE);
        assertThat(result.matchPhase()).isNotEqualTo(MatchPhase.CONTENT);
        assertThat(result.contentMatch()).isNull(); // ...so the role is never attached to a non-CONTENT win
    }

    // ── US2: relative-to-token + creation precedence + defines-dominant ───────────────────────────

    @Test
    void labelIsRelativeToTheQueriedTable() {
        LuceneArtifactSearch search = indexOf(
                changeset("liquibase.changeset:ol", List.of("order_line"), List.of("orders")));

        RankedResult asDefiner = byId(search(search, "order_line"), "liquibase.changeset:ol");
        assertThat(asDefiner.contentMatch().role()).isEqualTo(ContentMatchRole.DEFINES);
        assertThat(asDefiner.contentMatch().matchedTable()).isEqualTo("order_line");

        RankedResult asReferencer = byId(search(search, "orders"), "liquibase.changeset:ol");
        assertThat(asReferencer.contentMatch().role()).isEqualTo(ContentMatchRole.REFERENCES);
        assertThat(asReferencer.contentMatch().matchedTable()).isEqualTo("orders");
    }

    @Test
    void creationPrecedenceWhenSameTableIsBothCreatedAndReferenced() {
        // widget is in BOTH created and referenced of the same changeset → defining-set membership wins ⇒ DEFINES.
        LuceneArtifactSearch search = indexOf(
                changeset("liquibase.changeset:cp", List.of("widget"), List.of("widget")));

        assertThat(byId(search(search, "widget"), "liquibase.changeset:cp").contentMatch().role())
                .isEqualTo(ContentMatchRole.DEFINES);
    }

    @Test
    void multiTokenDifferingRoleResultIsDefinesDominantWithDecidingMatchedTable() {
        // One changeset, query hits TWO of its tokens with different roles (defines order_line, references orders).
        LuceneArtifactSearch search = indexOf(
                changeset("liquibase.changeset:ol", List.of("order_line"), List.of("orders")));

        RankedResult result = byId(search(search, "order_line orders"), "liquibase.changeset:ol");
        assertThat(result.matchedTokens()).containsExactly("order_line", "orders"); // both matched
        assertThat(result.contentMatch().role()).isEqualTo(ContentMatchRole.DEFINES); // defines-dominant
        assertThat(result.contentMatch().matchedTable()).isEqualTo("order_line");     // the deciding token
    }

    // ── US3 (search-layer slice): mixed CONTENT+BM25, multiset parity, determinism, degradation ───

    @Test
    void everyContentResultRanksAboveEveryBm25Result() {
        LuceneArtifactSearch search = indexOf(
                changeset("liquibase.changeset:zzz_create", List.of("widget"), List.of()),
                changeset("liquibase.changeset:a_alter1", List.of(), List.of("widget")),
                // BM25-only: mentions widget in PROSE only; name/qualifiedName do NOT contain the query
                // token (so no EXACT/PROBE), declares NO content tokens.
                artifact("java.class:com.example.AuditTrailListener", "java.class", "orders",
                        "AuditTrailListener", "com.example.AuditTrailListener",
                        "migrates the widget column during upgrade", "src/AuditTrailListener.java:L1-L9"));

        List<RankedResult> results = search(search, "widget");
        RankedResult bm25 = byId(results, "java.class:com.example.AuditTrailListener");
        assertThat(bm25.matchPhase()).isEqualTo(MatchPhase.BM25);
        int maxContentRank = results.stream().filter(r -> r.matchPhase() == MatchPhase.CONTENT)
                .mapToInt(RankedResult::rank).max().orElseThrow();
        assertThat(bm25.rank()).isGreaterThan(maxContentRank);
    }

    @Test
    void recallMultisetIsPreservedWhileOrderIsReordered() {
        LuceneArtifactSearch search = indexOf(
                changeset("liquibase.changeset:zzz_create", List.of("widget"), List.of()),
                changeset("liquibase.changeset:a_alter1", List.of(), List.of("widget")),
                changeset("liquibase.changeset:a_alter2", List.of(), List.of("widget")));

        List<String> contentIds = search(search, "widget").stream()
                .filter(r -> r.matchPhase() == MatchPhase.CONTENT).map(RankedResult::artifactId).toList();
        // Membership + count identical regardless of order (SC-003).
        assertThat(contentIds).containsExactlyInAnyOrder(
                "liquibase.changeset:zzz_create", "liquibase.changeset:a_alter1", "liquibase.changeset:a_alter2");
        // ...but the ORDER is NOT plain artifactId-ascending: the creator (highest id) is reordered to the front.
        assertThat(contentIds).isNotEqualTo(contentIds.stream().sorted().toList());
        assertThat(contentIds.get(0)).isEqualTo("liquibase.changeset:zzz_create");
    }

    @Test
    void orderingIsDeterministicAcrossRepeatedCalls() {
        LuceneArtifactSearch search = indexOf(
                changeset("liquibase.changeset:zzz_create", List.of("widget"), List.of()),
                changeset("liquibase.changeset:mmm_create", List.of("widget"), List.of()),
                changeset("liquibase.changeset:a_alter1", List.of(), List.of("widget")));

        List<String> first = search(search, "widget").stream().map(RankedResult::artifactId).toList();
        List<String> second = search(search, "widget").stream().map(RankedResult::artifactId).toList();
        assertThat(second).isEqualTo(first);
    }

    @Test
    void contentMatchWithEmptyDefiningSetDegradesToReferencesNeverFalseDefines() {
        // Simulates a pre-146 index / reference-only changeset: FIELD has the token but DEFINING_FIELD is absent.
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(SearchContentTokens.FIELD, List.of("widget")); // NO DEFINING_FIELD
        Evidence ev = new Evidence("test", "db/x.xml", 1, 1, "x", "fixture", Confidence.EXACT);
        Artifact legacy = new Artifact("liquibase.changeset:legacy", "liquibase.changeset", "root",
                "alice:9", "db/x.xml::alice:9", "summary", "alice 9 widget", "db/x.xml:L1", fields,
                "test", "generation-145", List.of(ev));
        LuceneArtifactSearch search = indexOf(legacy);

        RankedResult result = byId(search(search, "widget"), "liquibase.changeset:legacy");
        assertThat(result.matchPhase()).isEqualTo(MatchPhase.CONTENT);
        assertThat(result.contentMatch().role()).isEqualTo(ContentMatchRole.REFERENCES);
    }

    @Test
    void nonContentResultsCarryNoContentMatchLabel() {
        // An EXACT-by-name artifact with no content tokens at all → contentMatch null (FR-010 absence).
        LuceneArtifactSearch search = indexOf(
                artifact("java.class:com.example.Widget", "java.class", "orders", "Widget",
                        "com.example.Widget", "the Widget class", "src/Widget.java:L1"));
        RankedResult result = byId(search(search, "Widget"), "java.class:com.example.Widget");
        assertThat(result.matchPhase()).isIn(MatchPhase.EXACT, MatchPhase.PROBE, MatchPhase.BM25);
        assertThat(result.contentMatch()).isNull();
    }

    // ── T013a: the DEFINING field round-trips through save→load ───────────────────────────────────

    @Test
    void definingClassificationSurvivesSaveAndLoad(@TempDir Path workspace) {
        LuceneArtifactSearch search = indexOf(
                changeset("liquibase.changeset:zzz_create", List.of("widget"), List.of()),
                changeset("liquibase.changeset:a_alter1", List.of(), List.of("widget")));
        search.save(workspace);

        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(workspace);

        List<RankedResult> results = search(reloaded, "widget");
        assertThat(results.get(0).artifactId()).isEqualTo("liquibase.changeset:zzz_create");
        assertThat(byId(results, "liquibase.changeset:zzz_create").contentMatch().role())
                .isEqualTo(ContentMatchRole.DEFINES);
        assertThat(byId(results, "liquibase.changeset:a_alter1").contentMatch().role())
                .isEqualTo(ContentMatchRole.REFERENCES);
    }
}
