package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 338 (FR-013, SC-010) — a declared precision never reaches a ranking decision.
 *
 * <p>This is not the formality it sounds like. {@code ArtifactSearchDocument} writes precision with
 * {@code addKeyword}, which is a Lucene {@code StringField} — <em>indexed</em>, not merely stored.
 * An indexed term is one field-list edit away from being scoreable, and the failure that edit
 * produces is silent: results still come back, still look plausible, and are ordered partly by a
 * metadata field that describes how confident a producer was about a line range. Ranking a result
 * higher because its evidence is precisely located is a defensible product decision, but it is not
 * one this feature made, and it must not arrive by accident.
 *
 * <p>The comparison is over whole {@link RankedResult} records rather than ids alone. That is
 * deliberate and covers a second risk in the same assertion: {@code RankedResult.location} carries
 * feature 127's derived {@link io.effective.retrieval.core.api.model.RangePrecision}, a
 * different-but-adjacent concept whose name invites exactly the confusion RC-003 warns about. If
 * 338's producer-declared member ever leaks into that derived field, these cells fail.
 */
class EvidencePrecisionRankingNonUseTest {

    /** Nine artifacts across three kinds and two modules, with overlapping content tokens. */
    private static List<Artifact> corpus(boolean declarePrecision) {
        // Cycled so the corpus exercises every member rather than one — a leak that only affected,
        // say, FILE_LEVEL would survive a single-member fixture.
        //
        // Six of the nine declare and three stay silent. That MIX is load-bearing, and it was
        // MEASURED to be, not reasoned to be. With all nine declaring, the TQ-004f sabotage
        // (appending the declared member to searchableText) shifted every document's length norm
        // by the same amount: relative order survived, normalized scores survived, and
        // `rankingIsUnchangedByDeclaredPrecision` PASSED a real, live ranking leak while only the
        // free-text cell below caught it. Changing this one predicate to leave three documents
        // undeclared is what made the leak observable here.
        //
        // A partly-declared corpus is also the truthful one — FR-004's roster exists precisely
        // because some producers state nothing — so the fixture that detects the leak is the same
        // fixture that resembles production. That is not a coincidence: a uniform corpus hides
        // differential effects by construction, which is what a scoring leak IS.
        EvidencePrecision[] members = EvidencePrecision.values();
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            String module = i % 2 == 0 ? "orders" : "billing";
            String kind = switch (i % 3) {
                case 0 -> "java.class";
                case 1 -> "java.method";
                default -> "spring.bean";
            };
            String name = "OrderService" + i;
            String path = "src/main/java/com/example/" + name + ".java";
            Evidence evidence = declarePrecision && i % 3 != 2
                    ? new Evidence("test-fixture", path, 10 + i, 40 + i, name, "fixture",
                            Confidence.EXACT, members[i % members.length])
                    : new Evidence("test-fixture", path, 10 + i, 40 + i, name, "fixture",
                            Confidence.EXACT);
            artifacts.add(new Artifact(kind + ":com.example." + name, kind, module, name,
                    "com.example." + name, "summary for " + name,
                    "coordinates order workflow and billing reconciliation " + name, path,
                    Map.of(), "test-fixture", "generation-338", List.of(evidence)));
        }
        return artifacts;
    }

    private static LuceneArtifactSearch indexed(boolean declarePrecision) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(corpus(declarePrecision));
        return search;
    }

    /** Queries spanning the exact-id, name and content phases, so no single phase carries the test. */
    private static final List<String> QUERIES = List.of(
            "java.class:com.example.OrderService0",
            "OrderService",
            "orders",
            "billing reconciliation",
            "coordinates order workflow");

    @Test
    @DisplayName("every ranked result is component-identical with and without a declared precision")
    void rankingIsUnchangedByDeclaredPrecision() {
        LuceneArtifactSearch unstated = indexed(false);
        LuceneArtifactSearch stated = indexed(true);

        for (String query : QUERIES) {
            List<RankedResult> before = unstated.search(query, null, null, DEFAULT_CONTROLS);
            List<RankedResult> after = stated.search(query, null, null, DEFAULT_CONTROLS);

            // RankedResult is a record, so this compares every component — ids, ranks, scores,
            // matchPhase, matchedFields, matchedTokens, location and the rest — in order. An
            // id-only comparison would pass while scores and ranks silently reordered within ties.
            assertThat(after)
                    .as("query '%s': declaring a precision must not change any served component "
                            + "of any ranked result, in any position", query)
                    .isEqualTo(before);
            assertThat(before)
                    .as("query '%s' must return results, or the comparison above is two empty "
                            + "lists agreeing with each other", query)
                    .isNotEmpty();
        }
    }

    @Test
    @DisplayName("the two corpora really do differ, so the comparison is not self-vs-self")
    void theStatedCorpusActuallyCarriesPrecision() {
        // Without this, a fixture bug that dropped the precision argument would make every cell in
        // this class pass by comparing an index to an identical index. Asserted on the served
        // artifact, not on the fixture, so it also confirms the declaration survived indexing.
        Artifact served = indexed(true).getById("java.class:com.example.OrderService0")
                .orElseThrow();
        // Exact member, not isNotNull() (TQ-001): "some precision was declared" would pass on a
        // fixture that had silently collapsed to one member, and a single-member corpus cannot
        // detect a leak that only affects one of the four.
        assertThat(served.evidence().getFirst().precision())
                .as("the 'stated' corpus must actually state something, and state what it meant to")
                .isEqualTo(EvidencePrecision.EXACT_RANGE);

        Artifact unstatedServed = indexed(false).getById("java.class:com.example.OrderService0")
                .orElseThrow();
        assertThat(unstatedServed.evidence().getFirst().precision())
                .as("and the 'unstated' corpus must actually state nothing")
                .isNull();

        // The mix itself is pinned, because it is what makes the ranking cell able to fail. A later
        // tidy-up that made every fixture declare would silently restore the false green described
        // in corpus()'s comment, and nothing else in this class would notice.
        assertThat(indexed(true).getById("spring.bean:com.example.OrderService2").orElseThrow()
                .evidence().getFirst().precision())
                .as("the 'stated' corpus must keep some producers silent, or a differential "
                        + "scoring leak becomes invisible to every cell here")
                .isNull();
    }

    @Test
    @DisplayName("a member name is not reachable as free text: the keyword does not enter the text path")
    void memberNamesAreNotSearchableAsContent() {
        LuceneArtifactSearch stated = indexed(true);

        for (EvidencePrecision member : EvidencePrecision.values()) {
            assertThat(stated.search(member.name(), null, null, DEFAULT_CONTROLS))
                    .as("searching for '%s' must not surface artifacts merely because their "
                            + "evidence declares it — that would make an internal metadata "
                            + "vocabulary part of the query language", member)
                    .isEmpty();
        }
    }
}
