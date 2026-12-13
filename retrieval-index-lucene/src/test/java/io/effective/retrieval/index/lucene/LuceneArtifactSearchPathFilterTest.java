package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 091b (T010, T011, SC-001, SC-002): path-glob narrowing behavior on the Lucene path.
 *
 * <p>Fixture: 4+ artifacts in ≥3 path subtrees and ≥2 file extensions, all named "Transfer*" so
 * the deterministic PROBE phase drives ranking (scores are per-doc functions ⇒ byte-identical
 * under pathFilter per SC-001).
 *
 * <p>T010 covers: single-glob narrowing, multi-glob OR = union, extension filter, kind∩path
 * intersection, empty/null = no-op, unsatisfiable ⇒ empty, :L-suffix tolerance, "unknown" sentinel.
 * T011 covers: order+set invariance (survivor list equals unfiltered restricted to survivors,
 * same relative order), PROBE scores byte-identical (SC-001), BM25 rescale documented.
 */
class LuceneArtifactSearchPathFilterTest {

    private static final RetrievalControls CONTROLS =
            new RetrievalControls(0.0, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());

    // ≥3 path subtrees, ≥2 extensions
    private static final String SERVICE_A = "module/src/main/java/com/example/service/TransferService.java";
    private static final String SERVICE_B = "module/src/main/java/com/example/service/TransferAmount.java";
    private static final String REPO_C    = "module/src/main/java/com/example/repo/TransferRepo.java";
    private static final String TEST_D    = "module/src/test/java/com/example/TransferTest.java";
    private static final String TEMPLATE_E = "module/src/main/resources/templates/Transfer.ftl";

    private LuceneArtifactSearch search;

    @BeforeEach
    void indexFixture() {
        search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.method:com.example.service.TransferService#m", "java.method",
                        "orders", "transferMethod", "com.example.service.TransferService.transferMethod",
                        "transfer service method", SERVICE_A, "java-source"),
                artifact("java.class:com.example.service.TransferAmount", "java.class",
                        "orders", "transferAmount", "com.example.service.TransferAmount",
                        "transfer amount service", SERVICE_B, "java-source"),
                artifact("java.class:com.example.repo.TransferRepo", "java.class",
                        "orders", "transferRepo", "com.example.repo.TransferRepo",
                        "transfer repository", REPO_C, "java-source"),
                artifact("java.class:com.example.TransferTest", "java.class",
                        "orders", "transferTest", "com.example.TransferTest",
                        "transfer test verify", TEST_D, "java-source"),
                artifact("java.class:com.example.TransferTemplate", "java.class",
                        "orders", "transferTemplate", "com.example.TransferTemplate",
                        "transfer template view", TEMPLATE_E, "freemarker")),
                "generation-091b");
    }

    private List<String> ids(QueryFilters filters) {
        return search.searchCandidates("transfer", null, null, CONTROLS.withQueryFilters(filters))
                .stream().map(RankedResult::artifactId).toList();
    }

    private List<RankedResult> ranked(QueryFilters filters) {
        return search.searchCandidates("transfer", null, null, CONTROLS.withQueryFilters(filters));
    }

    private List<String> unfilteredIds() {
        return ids(QueryFilters.empty());
    }

    // ---- T010: single-glob narrowing (SC-002) ----

    @Test
    void singleGlobKeepsExactlyAntMatcherSurvivors() {
        String glob = "**/service/**";
        QueryFilters filters = pathFilter(glob);
        List<String> result = ids(filters);

        // Oracle: AntPathMatcher over the stored paths
        AntPathMatcher matcher = new AntPathMatcher(glob);
        List<String> oracleIds = List.of(SERVICE_A, SERVICE_B).stream()
                .filter(matcher::matches)
                .map(path -> artifactIdForPath(path))
                .filter(id -> id != null)
                .collect(Collectors.toList());

        assertThat(result).containsExactlyInAnyOrderElementsOf(oracleIds);
        assertThat(result).contains(
                "java.method:com.example.service.TransferService#m",
                "java.class:com.example.service.TransferAmount");
        assertThat(result).doesNotContain(
                "java.class:com.example.repo.TransferRepo",
                "java.class:com.example.TransferTest",
                "java.class:com.example.TransferTemplate");
    }

    @Test
    void multiGlobOrEqualsUnionOfSurvivors() {
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**/service/**", "**/repo/**"));
        List<String> result = ids(filters);
        assertThat(result).containsExactlyInAnyOrder(
                "java.method:com.example.service.TransferService#m",
                "java.class:com.example.service.TransferAmount",
                "java.class:com.example.repo.TransferRepo");
        assertThat(result).doesNotContain(
                "java.class:com.example.TransferTest",
                "java.class:com.example.TransferTemplate");
    }

    @Test
    void javaExtensionFilterKeepsOnlyJavaArtifacts() {
        QueryFilters filters = pathFilter("**/*.java");
        List<String> result = ids(filters);
        assertThat(result).containsExactlyInAnyOrder(
                "java.method:com.example.service.TransferService#m",
                "java.class:com.example.service.TransferAmount",
                "java.class:com.example.repo.TransferRepo",
                "java.class:com.example.TransferTest");
        // .ftl artifact excluded
        assertThat(result).doesNotContain("java.class:com.example.TransferTemplate");
    }

    @Test
    void pathFilterAndKindFilterIntersection() {
        // **/*.java AND kind=java.class ⇒ only java.class artifacts with .java paths
        QueryFilters filters = new QueryFilters(Set.of("java.class"), Set.of(), Set.of(), Set.of(),
                TestScope.ANY, Set.of("**/*.java"));
        List<String> result = ids(filters);
        assertThat(result).containsExactlyInAnyOrder(
                "java.class:com.example.service.TransferAmount",
                "java.class:com.example.repo.TransferRepo",
                "java.class:com.example.TransferTest");
        // method excluded by kindFilter; .ftl excluded by pathFilter
        assertThat(result).doesNotContain(
                "java.method:com.example.service.TransferService#m",
                "java.class:com.example.TransferTemplate");
    }

    @Test
    void emptyPathFilterIsNoOp() {
        // empty pathFilter = byte-identical to no filter (FR-010)
        QueryFilters empty = QueryFilters.empty();
        QueryFilters withEmptyPath = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(),
                TestScope.ANY, Set.of());
        assertThat(ids(withEmptyPath)).containsExactlyElementsOf(ids(empty));
    }

    @Test
    void unsatisfiableGlobReturnsEmptySet() {
        QueryFilters filters = pathFilter("**/nonexistent-subtree/**");
        assertThat(ids(filters)).isEmpty();
    }

    @Test
    void unknownSentinelMatchedOnlyByBareDoubleStar() {
        // Index an artifact with "unknown" sourceLocation (reconstruction sentinel)
        LuceneArtifactSearch withUnknown = new LuceneArtifactSearch();
        withUnknown.index(List.of(
                artifact("java.class:com.example.Unknown", "java.class", "orders",
                        "unknownTransfer", "com.example.Unknown", "transfer unknown", "unknown", "java-source")
        ), "gen-unknown");

        List<String> bareStarResult = withUnknown.searchCandidates("transfer", null, null,
                CONTROLS.withQueryFilters(pathFilter("**"))).stream()
                .map(RankedResult::artifactId).toList();
        assertThat(bareStarResult).contains("java.class:com.example.Unknown");

        List<String> javaResult = withUnknown.searchCandidates("transfer", null, null,
                CONTROLS.withQueryFilters(pathFilter("**/*.java"))).stream()
                .map(RankedResult::artifactId).toList();
        assertThat(javaResult).doesNotContain("java.class:com.example.Unknown");
    }

    @Test
    void colonLSuffixedStoredPathIsMatchedByGlob() {
        // Index an artifact with a :L suffix in the stored path
        LuceneArtifactSearch withSuffix = new LuceneArtifactSearch();
        withSuffix.index(List.of(
                artifact("java.method:com.example.TransferSvc#m", "java.method", "orders",
                        "transferMethod", "com.example.TransferSvc.transferMethod",
                        "transfer service", "src/main/java/TransferSvc.java:L10-L20", "java-source")
        ), "gen-lsuffix");

        List<String> result = withSuffix.searchCandidates("transfer", null, null,
                CONTROLS.withQueryFilters(pathFilter("**/*.java"))).stream()
                .map(RankedResult::artifactId).toList();
        assertThat(result).contains("java.method:com.example.TransferSvc#m");
    }

    // ---- T011: order+set+score invariance (SC-001) ----

    @Test
    void filteredOrderedIdListEqualsUnfilteredRestrictedToSurvivors() {
        // For every pathFilter, survivors appear in the same relative order as in unfiltered results
        List<String> all = unfilteredIds();
        String glob = "**/service/**";
        List<String> filtered = ids(pathFilter(glob));

        // Compute expected: unfiltered ids whose path matches the glob
        AntPathMatcher matcher = new AntPathMatcher(glob);
        List<String> expected = all.stream()
                .filter(id -> {
                    String path = pathForId(id);
                    return path != null && (matcher.matches(path) || matcher.matches(stripLSuffix(path)));
                })
                .toList();

        assertThat(filtered).containsExactlyElementsOf(expected);
    }

    @Test
    void probePhaseScoresAreByteidentialForSurvivors() {
        // PROBE phase scores are per-doc functions ⇒ filtering leaves them byte-identical (SC-001)
        List<RankedResult> unfiltered = ranked(QueryFilters.empty());
        List<RankedResult> filtered = ranked(pathFilter("**/*.java"));

        for (RankedResult r : filtered) {
            RankedResult orig = unfiltered.stream()
                    .filter(u -> u.artifactId().equals(r.artifactId()))
                    .findFirst().orElseThrow(() ->
                            new AssertionError("Survivor " + r.artifactId() + " not in unfiltered set"));
            assertThat(r.matchPhase()).isIn(MatchPhase.PROBE, MatchPhase.EXACT);
            assertThat(r.score()).isCloseTo(orig.score(), within(1e-9));
        }
    }

    @Test
    void probeOrderedIdListSubsetEquality() {
        List<String> all = unfilteredIds();
        List<String> filtered = ids(pathFilter("**/service/**"));
        // filtered is a prefix-ordered subset of all
        int prevIdx = -1;
        for (String id : filtered) {
            int idx = all.indexOf(id);
            assertThat(idx).as("id '%s' must appear in unfiltered results", id).isGreaterThanOrEqualTo(0);
            assertThat(idx).as("relative order preserved for '%s'", id).isGreaterThan(prevIdx);
            prevIdx = idx;
        }
    }

    @Test
    void filteredQueryIsDeterministicAcrossRuns() {
        QueryFilters filters = pathFilter("**/service/**");
        assertThat(ids(filters)).containsExactlyElementsOf(ids(filters));
    }

    // ---- helpers ----

    private static QueryFilters pathFilter(String glob) {
        return new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of(glob));
    }

    private String artifactIdForPath(String path) {
        if (SERVICE_A.equals(path)) return "java.method:com.example.service.TransferService#m";
        if (SERVICE_B.equals(path)) return "java.class:com.example.service.TransferAmount";
        if (REPO_C.equals(path)) return "java.class:com.example.repo.TransferRepo";
        if (TEST_D.equals(path)) return "java.class:com.example.TransferTest";
        if (TEMPLATE_E.equals(path)) return "java.class:com.example.TransferTemplate";
        return null;
    }

    private String pathForId(String id) {
        return switch (id) {
            case "java.method:com.example.service.TransferService#m" -> SERVICE_A;
            case "java.class:com.example.service.TransferAmount" -> SERVICE_B;
            case "java.class:com.example.repo.TransferRepo" -> REPO_C;
            case "java.class:com.example.TransferTest" -> TEST_D;
            case "java.class:com.example.TransferTemplate" -> TEMPLATE_E;
            default -> null;
        };
    }

    private static String stripLSuffix(String path) {
        if (path == null) return null;
        int idx = path.lastIndexOf(":L");
        return idx >= 0 ? path.substring(0, idx) : path;
    }

    // ---- F-1 integration: @ in path (ANYSTRING extended-syntax — disabled under NONE) ----

    @Test
    void atSignGlobMatchesAngularPathAndNotPlainPath() {
        // F-1 integration: index an artifact at src/@angular/core/app.component.ts and verify that
        // the pathFilter ["src/@angular/**"] returns it while ["src/angular/**"] does NOT.
        // Under RegExp.NONE, @ is treated as a literal char (ANYSTRING syntax disabled).
        LuceneArtifactSearch withAngular = new LuceneArtifactSearch();
        String angularPath = "src/@angular/core/app.component.ts";
        withAngular.index(List.of(
                artifact("js.file:src/@angular/core/app.component.ts", "js.file",
                        "frontend", "appComponent", "src/@angular/core/app.component.ts",
                        "angular component transfer", angularPath, "js-source")
        ), "gen-angular");

        List<String> matchedByAtGlob = withAngular.searchCandidates("transfer", null, null,
                CONTROLS.withQueryFilters(pathFilter("src/@angular/**"))).stream()
                .map(RankedResult::artifactId).toList();
        assertThat(matchedByAtGlob).contains("js.file:src/@angular/core/app.component.ts");

        List<String> matchedByPlainGlob = withAngular.searchCandidates("transfer", null, null,
                CONTROLS.withQueryFilters(pathFilter("src/angular/**"))).stream()
                .map(RankedResult::artifactId).toList();
        assertThat(matchedByPlainGlob).doesNotContain("js.file:src/@angular/core/app.component.ts");
    }
}
