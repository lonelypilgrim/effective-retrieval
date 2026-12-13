package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 351 (FR-012, serve-path leg) — a FRESH instance must be able to open an index that a
 * PREVIOUS process built under a non-default mode.
 *
 * <p><b>The hole this closes.</b> Every other test in this feature builds and reads through the
 * SAME {@code LuceneArtifactSearch}, which has necessarily been configured — so the instance's
 * {@code currentTokenizationMode} already agrees with the stamp and {@code load()} is satisfied
 * trivially. Production does not work that way. {@code RetrievalRuntimeFactory.create} constructs
 * the instance and never configures it; the only two production {@code configure} calls live inside
 * {@code IndexingCoordinator.commitToLucene}, i.e. only during an index RUN. So a process that only
 * SERVES — {@code er search} in a new shell, or an MCP server restart — reached {@code load()} with
 * the built-in default and refused any identifier-aware index on disk, with an error claiming "the
 * active profile selects legacy" when the profile said the opposite, because the serve path never
 * read the profile at all.
 *
 * <p>That made the opt-in unusable across a process boundary and made the feature's own quickstart
 * loop forever: index, search, refused, "re-index" — which rebuilds the same index and is refused
 * the same way. Gate B could not see it either: its harness drives one long-lived server that
 * indexes and searches in-process, so {@code load()} is never reached with a changed mode.
 *
 * <p>So this test does the one thing the rest of the suite structurally cannot: it throws the
 * building instance away.
 */
class ServePathTokenizationModeTest {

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

    /** Process 1: build and commit under {@code mode}, then discard the instance. */
    private static void buildAndDiscard(Path workspace, String mode) {
        LuceneArtifactSearch builder = new LuceneArtifactSearch();
        builder.configure(profileWith(mode), d -> { });
        builder.indexFullRebuildToWorkspace(workspace, List.of(BODY_ONLY), "gen-1");
    }

    @Test
    void aFreshInstanceConfiguredFromTheProfileOpensAnIdentifierAwareIndex(@TempDir Path workspace) {
        buildAndDiscard(workspace, "identifier-aware");

        // Process 2: exactly what RetrievalRuntimeFactory.create + loadStoredIndex must do.
        LuceneArtifactSearch server = new LuceneArtifactSearch();
        server.configure(profileWith("identifier-aware"), d -> { });

        assertThatCode(() -> server.load(workspace)).doesNotThrowAnyException();
        assertThat(server.servedTokenizationMode()).isEqualTo("identifier-aware");
        assertThat(server.search("container", null, null, LuceneArtifactSearchFixtures.DEFAULT_CONTROLS))
                .as("the reopened index really is the split one")
                .isNotEmpty();
    }

    /** The same for legacy, so the assertion above cannot pass by the mode being ignored. */
    @Test
    void aFreshInstanceOpensALegacyIndexAndStillDoesNotSplit(@TempDir Path workspace) {
        buildAndDiscard(workspace, "legacy");

        LuceneArtifactSearch server = new LuceneArtifactSearch();
        server.configure(profileWith("legacy"), d -> { });

        assertThatCode(() -> server.load(workspace)).doesNotThrowAnyException();
        assertThat(server.servedTokenizationMode()).isEqualTo("legacy");
        assertThat(server.search("container", null, null, LuceneArtifactSearchFixtures.DEFAULT_CONTROLS))
                .isEmpty();
    }

    /**
     * The guard still fires when the profile genuinely disagrees with the stamp — which is FR-012's
     * actual purpose. This is what separates "the serve path now reads the profile" from "the serve
     * path stopped checking".
     */
    @Test
    void aFreshInstanceStillRefusesAnIndexTheProfileDisagreesWith(@TempDir Path workspace) {
        buildAndDiscard(workspace, "identifier-aware");

        LuceneArtifactSearch server = new LuceneArtifactSearch();
        server.configure(profileWith("legacy"), d -> { });

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> server.load(workspace))
                .isInstanceOf(LuceneArtifactSearchException.class)
                .hasMessageContaining("identifier-aware")
                .hasMessageContaining("legacy");
    }
}
