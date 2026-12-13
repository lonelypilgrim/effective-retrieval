package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
import java.util.List;
import java.util.Set;
import org.apache.lucene.util.automaton.TooComplexToDeterminizeException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SearchFilterComplexityTest {
    private static final String ALLOWED = "java.class:fixture.Allowed";
    private static final String BLOCKED = "java.class:fixture.Blocked";
    private static final String PASSING_TOKEN = "a".repeat(314);
    private static final String COMPLEX_TOKEN = "a".repeat(315);
    private static final String COMPLEX_GLOB = "*a?".repeat(128) + "Z";
    private static final String ALLOWED_GLOB = "src/main/java/allowed/*.java";
    private static final String BLOCKED_GLOB = "src/main/java/blocked/*.java";

    private LuceneArtifactSearch search;

    @BeforeEach
    void index() {
        search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact(ALLOWED, "java.class", "fixture", "TransferAllowed" + PASSING_TOKEN,
                        "fixture.TransferAllowed" + PASSING_TOKEN, "transfer approved",
                        "src/main/java/allowed/TransferAllowed.java:L1-L8", "fixture"),
                artifact(BLOCKED, "java.class", "fixture", "TransferBlocked", "fixture.TransferBlocked",
                        "transfer blocked", "src/main/java/blocked/TransferBlocked.java:L1-L6", "fixture")),
                "generation-409-index");
    }

    @AfterEach
    void close() {
        search.close();
    }

    @Test
    void requiredTokenCompilerRefusesTheAuditInputAndPreservesNearbyMatches() {
        assertThat(ids(Set.of(), Set.of(), Set.of())).containsExactlyInAnyOrder(ALLOWED, BLOCKED);
        assertThat(ids(Set.of(PASSING_TOKEN), Set.of(), Set.of())).containsExactly(ALLOWED);
        assertThat(ids(Set.of("approved"), Set.of(), Set.of())).containsExactly(ALLOWED);

        assertRefusal("requiredTokens", Set.of(COMPLEX_TOKEN), Set.of(), Set.of());
    }

    @Test
    void prohibitedTokenCompilerRefusesTheAuditInputWithoutDroppingExclusion() {
        assertThat(ids(Set.of(), Set.of(), Set.of())).containsExactlyInAnyOrder(ALLOWED, BLOCKED);
        assertThat(ids(Set.of(), Set.of(PASSING_TOKEN), Set.of())).containsExactly(BLOCKED);

        assertRefusal("prohibitedTokens", Set.of(), Set.of(COMPLEX_TOKEN), Set.of());
        assertThat(ids(Set.of(), Set.of("blocked"), Set.of())).containsExactly(ALLOWED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void syntaxValidPathRefusesTheWholeGlobOr(boolean includeMatchingGlob) {
        assertThat(LuceneArtifactSearch.isValidGlobRegex(COMPLEX_GLOB)).isTrue();
        assertThat(ids(Set.of(), Set.of(), Set.of(ALLOWED_GLOB))).containsExactly(ALLOWED);
        Set<String> paths = includeMatchingGlob ? Set.of(ALLOWED_GLOB, COMPLEX_GLOB) : Set.of(COMPLEX_GLOB);

        assertRefusal("pathFilter", Set.of(), Set.of(), paths);
    }

    @Test
    void successfulPathOrAndAnalyzerNoOpRetainTheSameRankedRows() {
        List<RankedResult> unfiltered = search(Set.of(), Set.of(), Set.of());

        assertThat(unfiltered).extracting(RankedResult::artifactId).containsExactlyInAnyOrder(ALLOWED, BLOCKED);
        assertThat(search(Set.of("!!!"), Set.of(), Set.of(ALLOWED_GLOB, BLOCKED_GLOB)))
                .containsExactlyElementsOf(unfiltered);
    }

    private List<String> ids(Set<String> required, Set<String> prohibited, Set<String> paths) {
        return search(required, prohibited, paths).stream().map(RankedResult::artifactId).toList();
    }

    private List<RankedResult> search(Set<String> required, Set<String> prohibited, Set<String> paths) {
        var filters = new QueryFilters(Set.of(), Set.of(), required, prohibited, TestScope.ANY, paths);
        return search.searchCandidates("transfer", null, null, RetrievalControls.defaults().withQueryFilters(filters));
    }

    private void assertRefusal(String control, Set<String> required, Set<String> prohibited, Set<String> paths) {
        assertThatThrownBy(() -> search(required, prohibited, paths))
                .isExactlyInstanceOf(SearchFilterComplexityException.class)
                .hasMessage("Search filter exceeds the compiler work limit for " + control)
                .hasCauseExactlyInstanceOf(TooComplexToDeterminizeException.class)
                .satisfies(failure -> assertThat(((SearchFilterComplexityException) failure).control())
                        .isEqualTo(control));
    }
}
