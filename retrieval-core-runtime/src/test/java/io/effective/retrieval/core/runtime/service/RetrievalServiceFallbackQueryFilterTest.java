package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 091a Gate-2 FIX 1: pins the in-memory FALLBACK filter path
 * ({@code RetrievalService.matchesFilters} / {@code isTestSourceLocation}), reachable ONLY when
 * {@code artifactSearch == null}. Unlike the Lucene path (StandardAnalyzer term-equality), the
 * fallback uses case-insensitive SUBSTRING matching over {@code searchableText}; this class pins
 * that documented divergence with EXACT assertions.
 *
 * <p>All fixtures match the query by {@code name}/{@code qualifiedName} substring (the fallback
 * {@code match()} never reads searchableText), so the filters alone decide which survive. The
 * fallback ranks survivors by match phase, then score descending, then artifactId ascending; with
 * uniform PROBE/0.85 matches the surviving order is artifactId ascending.
 */
class RetrievalServiceFallbackQueryFilterTest {

    private static RetrievalService fallbackService(List<Artifact> artifacts) {
        // artifactSearch == null ⇒ the in-memory fallback path is taken.
        RetrievalService service = new RetrievalService();
        service.addArtifacts(artifacts);
        return service;
    }

    private static RetrievalControls controls(QueryFilters filters) {
        return new RetrievalControls(0.0, 50, 32768, 8, 8, 200, true, Set.of(), Set.of())
                .withQueryFilters(filters);
    }

    private static List<String> ids(List<RankedResult> results) {
        return results.stream().map(RankedResult::artifactId).toList();
    }

    /** Builds an artifact whose id is {@code kind:seq} (so it satisfies the id/kind-prefix rule). */
    private static Artifact artifact(String kind, String seq, String producer, String name,
            String searchableText, String sourceLocation) {
        String id = kind + ":" + seq;
        Evidence evidence = new Evidence("fallback-test", sourceLocation, 1, 1, "snippet", "fixture",
                Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, "com.example." + name, "summary " + name,
                searchableText, sourceLocation, Map.of(), producer, "generation-fallback",
                List.of(evidence));
    }

    private static Artifact javaClass(String seq, String name, String searchableText, String sourceLocation) {
        return artifact("java.class", seq, "java-source", name, searchableText, sourceLocation);
    }

    // ---- requiredTokens: AND across multiple tokens -------------------------------------------

    @Test
    void requiredTokensAreAndedAndSurviveInArtifactIdOrder() {
        List<Artifact> artifacts = List.of(
                javaClass("a1", "OrderAlpha", "transfer amount ledger", "src/main/A.java"),
                javaClass("a2", "OrderBeta", "transfer only", "src/main/B.java"),
                javaClass("a3", "OrderGamma", "amount only", "src/main/C.java"),
                javaClass("a4", "OrderDelta", "transfer amount extra", "src/main/D.java"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(),
                Set.of("transfer", "amount"), Set.of(), TestScope.ANY, Set.of());

        List<RankedResult> results = fallbackService(artifacts).searchArtifacts("Order", null, "orders",
                controls(filters));

        // Only a1 and a4 contain BOTH tokens; emitted in artifactId-ascending order.
        assertThat(ids(results)).containsExactly("java.class:a1", "java.class:a4");
    }

    // ---- prohibitedTokens: AND-NOT ------------------------------------------------------------

    @Test
    void prohibitedTokensRemoveAnyArtifactContainingThem() {
        List<Artifact> artifacts = List.of(
                javaClass("a1", "OrderAlpha", "stable api", "src/main/A.java"),
                javaClass("a2", "OrderBeta", "deprecated api", "src/main/B.java"),
                javaClass("a3", "OrderGamma", "internal legacy", "src/main/C.java"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(),
                Set.of(), Set.of("deprecated", "legacy"), TestScope.ANY, Set.of());

        List<RankedResult> results = fallbackService(artifacts).searchArtifacts("Order", null, "orders",
                controls(filters));

        assertThat(ids(results)).containsExactly("java.class:a1");
    }

    // ---- kindFilter OR + producerFilter OR ----------------------------------------------------

    @Test
    void kindFilterMultiValueOrAndProducerFilterOrIntersect() {
        List<Artifact> artifacts = List.of(
                artifact("java.class", "a1", "java-source", "OrderAlpha", "x", "src/main/A.java"),
                artifact("java.method", "a2", "java-source", "OrderBeta", "x", "src/main/B.java"),
                artifact("js.file", "a3", "javascript", "OrderGamma", "x", "src/main/C.js"),
                artifact("java.class", "a4", "freemarker", "OrderDelta", "x", "src/main/D.ftl"));
        // kind in {java.class, java.method} AND producer in {java-source}.
        QueryFilters filters = new QueryFilters(Set.of("java.class", "java.method"),
                Set.of("java-source"), Set.of(), Set.of(), TestScope.ANY, Set.of());

        List<RankedResult> results = fallbackService(artifacts).searchArtifacts("Order", null, "orders",
                controls(filters));

        // java.class:a1 (class/java-source) + java.method:a2 (method/java-source);
        // js.file:a3 wrong kind, java.class:a4 wrong producer. Ordered by artifactId ascending.
        assertThat(ids(results)).containsExactly("java.class:a1", "java.method:a2");
    }

    @Test
    void testScopeProdTestAnyPartitionBySourceLocation() {
        List<Artifact> artifacts = List.of(
                javaClass("a1", "OrderAlpha", "x", "src/main/java/A.java"),
                javaClass("a2", "OrderBeta", "x", "src/test/java/B.java"),
                javaClass("a3", "OrderGamma", "x", "src/main/java/C.java"));

        List<RankedResult> prod = fallbackService(artifacts).searchArtifacts("Order", null, "orders",
                controls(new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.PROD, Set.of())));
        List<RankedResult> test = fallbackService(artifacts).searchArtifacts("Order", null, "orders",
                controls(new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.TEST, Set.of())));
        List<RankedResult> any = fallbackService(artifacts).searchArtifacts("Order", null, "orders",
                controls(new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of())));

        assertThat(ids(prod)).containsExactly("java.class:a1", "java.class:a3");
        assertThat(ids(test)).containsExactly("java.class:a2");
        assertThat(ids(any)).containsExactly("java.class:a1", "java.class:a2", "java.class:a3");
    }

    // ---- The substring-vs-token divergence, pinned explicitly ---------------------------------

    @Test
    void requiredTokenMatchesAsCaseInsensitiveSubstringInFallbackOnly() {
        // FALLBACK-ONLY, INTENTIONAL divergence from the Lucene analyzer term-equality path:
        // requiredTokens=["cat"] matches searchableText "category" via substring containment.
        List<Artifact> artifacts = List.of(
                javaClass("a1", "OrderAlpha", "Category resolver", "src/main/A.java"),
                javaClass("a2", "OrderBeta", "concatenation helper", "src/main/B.java"),
                javaClass("a3", "OrderGamma", "dogfood only", "src/main/C.java"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(),
                Set.of("cat"), Set.of(), TestScope.ANY, Set.of());

        List<RankedResult> results = fallbackService(artifacts).searchArtifacts("Order", null, "orders",
                controls(filters));

        // "Category" (case-insensitive) and "conCATenation" both contain "cat"; "dogfood" does not.
        // On the Lucene path NONE of these would match the term "cat"; this looseness is fallback-only.
        assertThat(ids(results)).containsExactly("java.class:a1", "java.class:a2");
    }

    // ---- Empty/blank token handling + case-insensitivity, exact -------------------------------

    @Test
    void blankRequiredTokensAreDroppedSoFilterIsNoOp() {
        List<Artifact> artifacts = List.of(
                javaClass("a1", "OrderAlpha", "alpha text", "src/main/A.java"),
                javaClass("a2", "OrderBeta", "beta text", "src/main/B.java"));
        // Normalization drops blank/whitespace-only tokens ⇒ no required-token clause ⇒ all survive.
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(),
                Set.of("  ", ""), Set.of(), TestScope.ANY, Set.of());

        List<RankedResult> results = fallbackService(artifacts).searchArtifacts("Order", null, "orders",
                controls(filters));

        assertThat(ids(results)).containsExactly("java.class:a1", "java.class:a2");
    }

    @Test
    void requiredAndProhibitedTokenMatchingIsCaseInsensitive() {
        List<Artifact> artifacts = List.of(
                javaClass("a1", "OrderAlpha", "TRANSFER Amount", "src/main/A.java"),
                javaClass("a2", "OrderBeta", "Transfer DEPRECATED", "src/main/B.java"));
        // Required "transfer" (lowercase) matches "TRANSFER"; prohibited "deprecated" removes a2.
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(),
                Set.of("transfer"), Set.of("deprecated"), TestScope.ANY, Set.of());

        List<RankedResult> results = fallbackService(artifacts).searchArtifacts("Order", null, "orders",
                controls(filters));

        assertThat(ids(results)).containsExactly("java.class:a1");
    }

    // ---- T015: pathFilter in-memory fallback parity (091b) ------------------------------------

    @Test
    void pathFilterHonorsAntGlobInFallbackPath() {
        // With artifactSearch == null, matchesFilters must apply pathFilter via AntPathMatcher.
        List<Artifact> artifacts = List.of(
                javaClass("a1", "OrderAlpha", "transfer service", "src/main/service/Alpha.java"),
                javaClass("a2", "OrderBeta",  "transfer service", "src/main/service/Beta.java"),
                javaClass("a3", "OrderGamma", "transfer repo",    "src/main/repo/Gamma.java"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**/service/**"));

        List<RankedResult> results = fallbackService(artifacts).searchArtifacts("Order", null, "orders",
                controls(filters));

        assertThat(ids(results)).containsExactlyInAnyOrder("java.class:a1", "java.class:a2");
    }

    @Test
    void pathFilterEmptyIsNoOpInFallbackPath() {
        List<Artifact> artifacts = List.of(
                javaClass("a1", "OrderAlpha", "transfer service", "src/main/service/Alpha.java"),
                javaClass("a2", "OrderBeta",  "transfer repo",    "src/main/repo/Beta.java"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of());

        List<RankedResult> results = fallbackService(artifacts).searchArtifacts("Order", null, "orders",
                controls(filters));

        // empty pathFilter = all artifacts survive
        assertThat(ids(results)).containsExactlyInAnyOrder("java.class:a1", "java.class:a2");
    }

    @Test
    void pathFilterWithColonLSuffixMatchesInFallback() {
        // C2: :L-suffixed sourceLocation is matched by the glob after stripping the suffix.
        List<Artifact> artifacts = List.of(
                javaClass("a1", "OrderAlpha", "transfer service", "src/main/service/Alpha.java:L10-L20"),
                javaClass("a2", "OrderBeta",  "transfer repo",    "src/main/repo/Beta.java"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**/service/**"));

        List<RankedResult> results = fallbackService(artifacts).searchArtifacts("Order", null, "orders",
                controls(filters));

        assertThat(ids(results)).containsExactly("java.class:a1");
    }

    @Test
    void pathFilterMultiGlobOrEqualsUnionInFallback() {
        List<Artifact> artifacts = List.of(
                javaClass("a1", "OrderAlpha", "transfer service", "src/main/service/Alpha.java"),
                javaClass("a2", "OrderBeta",  "transfer repo",    "src/main/repo/Beta.java"),
                javaClass("a3", "OrderGamma", "transfer util",    "src/main/util/Gamma.java"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**/service/**", "**/repo/**"));

        List<RankedResult> results = fallbackService(artifacts).searchArtifacts("Order", null, "orders",
                controls(filters));

        assertThat(ids(results)).containsExactlyInAnyOrder("java.class:a1", "java.class:a2");
    }
}
