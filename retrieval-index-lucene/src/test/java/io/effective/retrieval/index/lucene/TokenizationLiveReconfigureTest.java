package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.RankedResult;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 351 (FR-012a, T014): a MID-LIFE re-configuration cannot install analyzers that disagree
 * with the index already being served.
 *
 * <p>{@code TokenizationStampMismatchTest} covers the open path — {@code load()} refusing a
 * disagreeing index. It cannot reach this hole. A long-lived server re-reads its profile while an
 * index is already open; if {@code configure()} swapped the analyzers and validated later, or never,
 * the query side would start asking for one vocabulary while the index held another. That is exactly
 * the defect this feature exists to remove, re-entered from the configuration side instead of the
 * upgrade path.
 *
 * <p>So the check runs BEFORE the assignment, and the assertions below test that ordering by its
 * only observable consequence: after a refused re-configuration the instance still answers correctly
 * under the mode its index was actually built with. A guard that validated after the swap would leave
 * the instance mis-analyzing, and every one of these searches would come back changed.
 */
class TokenizationLiveReconfigureTest {

    /**
     * <b>The probe word must be reachable ONLY through the analyzed body</b>, never through the
     * artifact's own name. Feature 066's affix/domain-core PROBE path splits {@code name} with
     * {@code CamelCaseTokenExpander.constituents} and never touches the analyzer, so an artifact
     * literally named {@code ContainerSearchService} answers {@code "container"} at PROBE under BOTH
     * modes — a fixture built that way would prove nothing about tokenization at all.
     *
     * <p>So this artifact is named {@code Widget} and carries the identifier only inside its flattened
     * searchable text. {@code "container"} can then reach it exclusively by the body being split,
     * which is the property under test.
     */
    private static final Artifact BODY_ONLY = artifact(
            "java.class:com.acme.Widget", "java.class", "core",
            "Widget", "com.acme.Widget",
            "java.class:com.acme.Widget java.class Widget com.acme.Widget "
                    + "com.acme.ContainerSearchService",
            "src/main/java/com/acme/Widget.java");

    private static ProjectProfile profileWith(String tokenization) {
        Map<String, Object> search = new HashMap<>();
        search.put("tokenization", tokenization);
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of("search", search), List.of(), Map.of(), null);
    }

    private static LuceneArtifactSearch indexedUnder(String tokenization) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(profileWith(tokenization), d -> { });
        search.index(List.of(BODY_ONLY), "gen-1");
        return search;
    }

    @Test
    void reconfiguringALegacyServedIndexToIdentifierAwareIsRefused() {
        LuceneArtifactSearch search = indexedUnder("legacy");

        assertThatThrownBy(() -> search.configure(profileWith("identifier-aware"), d -> { }))
                .isInstanceOf(LuceneArtifactSearchException.class)
                .hasMessageContaining("tokenization mode mismatch")
                .hasMessageContaining("built as legacy")
                .hasMessageContaining("profile selects identifier-aware");
    }

    @Test
    void reconfiguringAnIdentifierAwareServedIndexToLegacyIsRefused() {
        LuceneArtifactSearch search = indexedUnder("identifier-aware");

        assertThatThrownBy(() -> search.configure(profileWith("legacy"), d -> { }))
                .isInstanceOf(LuceneArtifactSearchException.class)
                .hasMessageContaining("tokenization mode mismatch")
                .hasMessageContaining("built as identifier-aware")
                .hasMessageContaining("profile selects legacy");
    }

    /**
     * The ordering assertion. After the refusal the instance must still behave as the mode its index
     * was built with — a legacy index still answers the whole identifier and still does NOT answer the
     * split word. If the guard ran after the swap, {@code "container"} would start matching here and
     * the instance would be serving a vocabulary its index does not hold.
     */
    @Test
    void aRefusedReconfigurationLeavesTheServingAnalyzersUntouched() {
        LuceneArtifactSearch search = indexedUnder("legacy");

        assertThatThrownBy(() -> search.configure(profileWith("identifier-aware"), d -> { }))
                .isInstanceOf(LuceneArtifactSearchException.class);

        List<RankedResult> whole = search.search("Widget", null, null, DEFAULT_CONTROLS);
        assertThat(whole).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.acme.Widget");

        // Still legacy: the body holds `com.acme.containersearchservice` as one undivided term, so
        // `container` reaches nothing. A guard that validated AFTER the swap would have installed the
        // identifier-aware query analyzer and this would be non-empty.
        assertThat(search.search("container", null, null, DEFAULT_CONTROLS)).isEmpty();
    }

    /**
     * A refused re-configuration must leave the instance's OTHER settings untouched too. The guard
     * runs before any field is assigned, so a rejected profile does not half take effect — the
     * instance is not left carrying the new profile's field weights while serving under the old
     * mode, which would be harder to reason about than a configuration that plainly failed.
     */
    @Test
    void aRefusedReconfigurationDoesNotPartiallyApplyTheRestOfTheProfile() {
        LuceneArtifactSearch search = indexedUnder("legacy");
        Map<String, Object> rejected = new HashMap<>();
        rejected.put("tokenization", "identifier-aware");
        rejected.put("testDerankingFactor", 0.11);
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of("search", rejected), List.of(), Map.of(), null);

        assertThatThrownBy(() -> search.configure(profile, d -> { }))
                .isInstanceOf(LuceneArtifactSearchException.class);

        // 0.11 was in the SAME profile as the rejected mode. If configure had assigned before
        // guarding, the deranking factor would now be 0.11 from a profile that was refused.
        assertThat(search.currentSettingsForTest().testDerankingFactor())
                .as("a refused profile must not leave its other settings behind")
                .isEqualTo(SearchSettings.DEFAULT.testDerankingFactor());
        assertThat(search.currentSettingsForTest().tokenization()).isEqualTo(TokenizationMode.LEGACY);
    }

    /** Re-configuring to the SAME mode is a no-op, not a refusal — an operator re-reading a profile. */
    @Test
    void reconfiguringToTheSameModeIsAccepted() {
        LuceneArtifactSearch search = indexedUnder("identifier-aware");

        assertThatCode(() -> search.configure(profileWith("identifier-aware"), d -> { }))
                .doesNotThrowAnyException();

        assertThat(search.search("container", null, null, DEFAULT_CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.acme.Widget");
    }

    /**
     * With no index open there is nothing to disagree with, so the mode is installed freely. Without
     * this the guard would make it impossible to select a mode before the first index is built.
     */
    @Test
    void selectingAModeBeforeAnyIndexExistsIsAccepted() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();

        assertThatCode(() -> search.configure(profileWith("identifier-aware"), d -> { }))
                .doesNotThrowAnyException();

        search.index(List.of(BODY_ONLY), "gen-1");
        assertThat(search.search("container", null, null, DEFAULT_CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.acme.Widget");
    }

    /**
     * A malformed profile value falls back to the default mode rather than throwing here — the
     * diagnostic is the report, and an unusable setting must not take a running server down.
     */
    @Test
    void aMalformedModeOnADefaultServedIndexFallsBackToTheDefaultWithoutRefusing() {
        // Indexed under THE DEFAULT so the malformed value's fallback lands on the same mode the
        // index carries. The point is that a malformed mode does not REFUSE; pinning the fixture to
        // "legacy" only worked while legacy happened to be the default.
        LuceneArtifactSearch search = indexedUnder(TokenizationMode.DEFAULT.wireValue());

        assertThatCode(() -> search.configure(profileWith("identifierAware"), d -> { }))
                .doesNotThrowAnyException();

        assertThat(search.search("Widget", null, null, DEFAULT_CONTROLS))
                .extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.acme.Widget");
    }
}
