package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 157 (T020/T-4, FR-019, D6/RISK-4): after an incremental commit, the SERVED index returns
 * the POST-edit document (not the pre-edit one), proving the committed FSDirectory is repointed and
 * the generation advanced. Also verifies eviction (an evicted id is absent after the commit).
 */
class SearchReflectsChangeTest {

    private Artifact a(String id, String name, String summaryText) {
        return artifact(id, "java.class", "root", name, "com.acme." + name,
                summaryText, "src/main/java/com/acme/" + name + ".java:L1-L9");
    }

    @Test
    void incrementalCommitServesPostEditDocumentAndEvictsStaleId(@TempDir Path workspace) {
        // Establish a persistent index via a full rebuild save.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                a("java.class:com.acme.Foo", "Foo", "old foo body"),
                a("java.class:com.acme.Stale", "Stale", "to be evicted")), "generation-1");
        search.save(workspace);

        Artifact preEdit = search.getById("java.class:com.acme.Foo").orElseThrow();
        assertThat(preEdit.searchableText()).contains("old foo body");

        // Incremental: Foo's body changed (new content) and Stale is evicted.
        Artifact editedFoo = a("java.class:com.acme.Foo", "Foo", "NEW foo body after edit");
        search.applyIncremental(workspace, List.of("java.class:com.acme.Stale"),
                List.of(editedFoo), "generation-2");

        // Served index returns the POST-edit document (FR-019).
        Optional<Artifact> postEdit = search.getById("java.class:com.acme.Foo");
        assertThat(postEdit).isPresent();
        assertThat(postEdit.get().searchableText()).contains("NEW foo body after edit");
        assertThat(postEdit.get().searchableText()).doesNotContain("old foo body");

        // The evicted id is absent.
        assertThat(search.getById("java.class:com.acme.Stale")).isEmpty();

        // The generation advanced on the served commit.
        assertThat(search.currentGenerationId()).contains("generation-2");
    }

    @Test
    void incrementalCommitSurvivesReloadFromDisk(@TempDir Path workspace) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(a("java.class:com.acme.Bar", "Bar", "v1")), "generation-1");
        search.save(workspace);
        search.applyIncremental(workspace, List.of(),
                List.of(a("java.class:com.acme.Bar", "Bar", "v2 committed")), "generation-2");

        // A FRESH search instance loading the on-disk index sees the committed incremental state.
        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(workspace);
        Artifact bar = reloaded.getById("java.class:com.acme.Bar").orElseThrow();
        assertThat(bar.searchableText()).contains("v2 committed");
        assertThat(reloaded.currentGenerationId()).contains("generation-2");
    }
}
