package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The PRICE of {@link TokenizationMode#IDENTIFIER_AWARE} being the default, stated explicitly so it
 * is a recorded property rather than a surprise.
 *
 * <p>Splitting identifiers buys recall — a prose word in an issue can reach the code it names — and
 * the evidence for the default flip is in {@link TokenizationMode#DEFAULT}: Recall@5 0.248 → 0.510
 * on the 43 Java tasks of SWE-bench Multilingual. It costs precision on SHARED SUFFIXES: every
 * `*Service`, `*Test`, `*Factory`, `*Manager` now shares a token with every other.
 *
 * <p>Three tests elsewhere failed on exactly this when the default flipped
 * ({@code CachedReaderInvalidationTest}, and two negative controls in
 * {@code LuceneArtifactSearchContainingTypeJoinTest}). Their fixtures were made
 * analyzer-independent because they are about caching and about the containing-type join. This
 * test exists so the behaviour they were incidentally pinning is still asserted SOMEWHERE, on
 * purpose.
 */
class IdentifierAwarePartialMatchTest {

    private static final RetrievalControls CONTROLS = RetrievalControls.defaults();

    @Test
    void aPartialIdentifierMatchesTheWholeCompoundUnderTheDefault() {
        // The mechanism, in both directions at once. `discontinue` reaching `discontinueOrder` is
        // exactly the recall the default was flipped for -- a prose word in an issue reaching the
        // code it names -- and exactly the precision it costs, because the query never named that
        // method. Two negative controls in LuceneArtifactSearchContainingTypeJoinTest relied on
        // this NOT happening and are pinned to LEGACY as a result.
        LuceneArtifactSearch search = indexOf(
                artifact("java.method:com.example.OrderService#discontinueOrder", "discontinueOrder"));

        assertThat(search.search("discontinue", null, null, CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.method:com.example.OrderService#discontinueOrder");
    }

    @Test
    void legacyAlsoReachesThePartialIdentifier_ViaTheWildcardProbe() {
        // Recorded because it corrects the obvious assumption. LEGACY is NOT "no partial matching":
        // it reaches the same row through the probe phase's constituent wildcard terms. So the
        // default flip does not INTRODUCE partial matching -- it moves it from a query-side probe
        // onto the index-side analyzer, where it also drives BM25F scoring. Asserting `isEmpty()`
        // here would have been a false contrast.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(TokenizationFixtures.profileWith(TokenizationMode.LEGACY), d -> { });
        search.index(List.of(
                artifact("java.method:com.example.OrderService#discontinueOrder", "discontinueOrder")));

        assertThat(search.search("discontinue", null, null, CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.method:com.example.OrderService#discontinueOrder");
    }

    private static LuceneArtifactSearch indexOf(Artifact... artifacts) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();   // inherits the DEFAULT
        search.index(List.of(artifacts));
        return search;
    }

    private static Artifact artifact(String id, String name) {
        String path = "src/main/java/com/example/Order.java";
        return new Artifact(id, "java.method", "billing", name, "com.example." + name, "summary",
                name, path, Map.of(), "test", "generation-1",
                List.of(new Evidence("test", path, 1, 1, id, "fixture", Confidence.EXACT)));
    }
}
