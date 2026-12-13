package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 351 — RC-004: a stamped-mode mismatch "self-heals as a full rebuild ... rather than
 * failing the operator's command".
 *
 * <p><b>Why this class exists, and what its absence cost.</b> {@code TokenizationModeRebuildTriggerTest}
 * proves the mode is a {@code ProfileInputHash} input and that a moved fingerprint yields
 * {@code Decision.FULL_REBUILD}. That is a test of the DECISION. Nothing tested that the decided
 * rebuild can EXECUTE — and it could not: {@code commitToLucene} calls {@code configure()} on the
 * live instance, whose FR-012a guard validates the stamp of the index currently served. On the
 * rebuild path that index is the OLD one, stamped with the OLD mode, so the guard threw and the
 * indexing job failed with {@code LuceneArtifactSearchException} before the rebuild it had already
 * chosen could run. The operator's only escape was deleting the index directory by hand, which is
 * precisely what RC-004 says must not be necessary.
 *
 * <p>Gate B found this, not the unit suite: the moat A/B builds arm 1 under {@code legacy}, flips the
 * profile, and re-indexes the SAME long-lived server. The second arm died in 22 seconds. A decision
 * oracle and an execution oracle are different oracles, and only one of them existed.
 *
 * <p>The guard itself is correct and stays: {@link LuceneArtifactSearch#configure} still refuses,
 * because a mid-life re-configuration that is NOT followed by a rebuild would leave the query side
 * asking for a vocabulary the index does not hold. What was missing is the sanctioned way through —
 * {@link LuceneArtifactSearch#configureForFullRebuild}, whose exemption is narrow and whose name
 * states it: the index whose stamp would be validated is being replaced by this same operation.
 */
class TokenizationModeRebuildExecutesTest {

    /** Named {@code Widget} so {@code "container"} is reachable ONLY through the analyzed body — feature
     * 066's PROBE path splits {@code name} without the analyzer and would answer under both modes. */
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

    /** A workspace holding a committed, loaded index built under {@code mode} — the coordinator's state
     * at the moment it decides a full rebuild. */
    private static LuceneArtifactSearch servedUnder(Path workspace, String mode) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(profileWith(mode), d -> { });
        search.indexFullRebuildToWorkspace(workspace, List.of(BODY_ONLY), "gen-1");
        search.load(workspace);
        assertThat(search.servedTokenizationMode()).isEqualTo(mode);
        return search;
    }

    @Test
    void aFullRebuildMayChangeTheModeOfTheIndexItReplaces(@TempDir Path workspace) {
        LuceneArtifactSearch search = servedUnder(workspace, "legacy");

        // The coordinator's rebuild path: adopt the new mode, then replace the index under it.
        assertThatCode(() -> search.configureForFullRebuild(profileWith("identifier-aware"), d -> { }))
                .doesNotThrowAnyException();
        search.indexFullRebuildToWorkspace(workspace, List.of(BODY_ONLY), "gen-2");
        search.load(workspace);

        assertThat(search.servedTokenizationMode()).isEqualTo("identifier-aware");
        // The rebuilt index actually holds split terms — the mode did not merely get stamped.
        assertThat(search.search("container", null, null, DEFAULT_CONTROLS))
                .as("a body-only identifier is reachable by its part after the rebuild")
                .isNotEmpty();
    }

    @Test
    void theSameRebuildWorksInTheOtherDirection(@TempDir Path workspace) {
        LuceneArtifactSearch search = servedUnder(workspace, "identifier-aware");

        assertThatCode(() -> search.configureForFullRebuild(profileWith("legacy"), d -> { }))
                .doesNotThrowAnyException();
        search.indexFullRebuildToWorkspace(workspace, List.of(BODY_ONLY), "gen-2");
        search.load(workspace);

        assertThat(search.servedTokenizationMode()).isEqualTo("legacy");
        assertThat(search.search("container", null, null, DEFAULT_CONTROLS))
                .as("legacy does not split, so the part is unreachable again")
                .isEmpty();
    }

    /**
     * Final review I1: a full rebuild that THROWS must not leave the analyzers over an index they
     * disagree with.
     *
     * <p>The rebuild adopts the new mode before it runs, because it has to write new-mode terms. If
     * it then fails — an OOM on a corpus-scale build is the realistic trigger, and this repository
     * has hit exactly that — the instance would otherwise keep new-mode analyzers over the old-mode
     * index it is STILL SERVING, for the rest of its life. Worse, {@code applyTokenizationMode}
     * early-returns when the mode is unchanged, so a later {@code configure} naming that same mode
     * would skip validation and never re-detect the divergence.
     *
     * <p>That is the difference between a window bounded by the atomic swap — which is what this
     * feature documents — and a window bounded by nothing.
     */
    @Test
    void aFailedRebuildRestoresTheModeItWasServingUnder(@TempDir Path workspace) {
        LuceneArtifactSearch search = servedUnder(workspace, "legacy");

        // Adopt the new mode exactly as the coordinator does, then fail the rebuild the same way it
        // would: a null artifact list makes indexFullRebuildToWorkspace throw.
        TokenizationMode prior = search.servedTokenizationModeEnum();
        search.configureForFullRebuild(profileWith("identifier-aware"), d -> { });
        assertThat(search.servedTokenizationModeEnum()).isEqualTo(TokenizationMode.IDENTIFIER_AWARE);

        // Fail at the realistic point: feature 270's pre-swap seam runs after the temp index is built
        // and before the atomic swap, which is where an OOM or an I/O failure actually lands.
        search.setFullRebuildPreSwapHookForTest(() -> {
            throw new IllegalStateException("simulated rebuild failure");
        });
        boolean threw = false;
        try {
            search.indexFullRebuildToWorkspace(workspace, List.of(BODY_ONLY), "gen-2");
        } catch (RuntimeException | Error expected) {
            threw = true;
            search.restoreServingTokenizationMode(prior);
        }
        assertThat(threw)
                .as("the seam must actually fail the rebuild, or this test proves nothing")
                .isTrue();

        assertThat(search.servedTokenizationModeEnum())
                .as("the analyzers must be back over the index still being served")
                .isEqualTo(TokenizationMode.LEGACY);
        assertThat(search.servedTokenizationMode())
                .as("and the stamp is unchanged, so analyzer and index agree again")
                .isEqualTo("legacy");
        assertThat(search.search("container", null, null, DEFAULT_CONTROLS))
                .as("legacy analysis is genuinely back — a part must not resolve")
                .isEmpty();
    }

    /**
     * The exemption is scoped to the rebuild. {@code configure} — the path a long-lived server takes
     * when it re-reads its profile WITHOUT re-indexing — must still refuse, or FR-012a is gone and
     * this fix has re-opened the hole it was meant to route around.
     */
    @Test
    void theOrdinaryConfigurePathStillRefuses(@TempDir Path workspace) {
        LuceneArtifactSearch search = servedUnder(workspace, "legacy");

        assertThatThrownBy(() -> search.configure(profileWith("identifier-aware"), d -> { }))
                .isInstanceOf(LuceneArtifactSearchException.class)
                .hasMessageContaining("identifier-aware");

        assertThat(search.servedTokenizationMode())
                .as("the refusal left the served index and its analyzers untouched")
                .isEqualTo("legacy");
    }
}
