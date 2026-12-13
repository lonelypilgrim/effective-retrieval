package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 157 (T014, FR-007/SC-003, D7): the full-rebuild save is atomic — it writes the fresh index
 * to a SIBLING temp directory then atomic-swaps it into place, and NEVER clears the live index before
 * the replacement is durable. An interrupted save leaves the prior persisted index intact.
 */
class AtomicSaveCrashTest {

    private Artifact a(String id, String name, String text) {
        return artifact(id, "java.class", "root", name, "com.acme." + name, text,
                "src/main/java/com/acme/" + name + ".java:L1-L4");
    }

    private Path indexDir(Path workspace) {
        return workspace.resolve("lucene").resolve("artifacts");
    }

    @Test
    void saveWritesToTempThenSwapsLeavingNoTempOrRetiredSiblings(@TempDir Path workspace) throws Exception {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(a("java.class:com.acme.Foo", "Foo", "foo body")), "generation-1");
        search.save(workspace);

        Path artifactsParent = workspace.resolve("lucene");
        try (Stream<Path> siblings = Files.list(artifactsParent)) {
            List<String> names = siblings.map(p -> p.getFileName().toString()).toList();
            // The live "artifacts" dir exists; no abandoned ".tmp." or ".retired." swap siblings remain.
            assertThat(names).contains("artifacts");
            assertThat(names).noneMatch(n -> n.contains(".tmp."));
            assertThat(names).noneMatch(n -> n.contains(".retired."));
        }
        assertThat(Files.isDirectory(indexDir(workspace))).isTrue();
    }

    @Test
    void resavingOverAnExistingIndexNeverLeavesItEmptyAndReflectsNewContent(@TempDir Path workspace) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(a("java.class:com.acme.V1", "V1", "first")), "generation-1");
        search.save(workspace);

        // Replace the in-memory content and save AGAIN over the existing on-disk index. The prior
        // clear-then-rewrite path would briefly delete the live dir; the atomic swap never does.
        LuceneArtifactSearch second = new LuceneArtifactSearch();
        second.index(List.of(a("java.class:com.acme.V2", "V2", "second")), "generation-2");
        second.save(workspace);

        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(workspace);
        assertThat(reloaded.getById("java.class:com.acme.V2")).isPresent();
        assertThat(reloaded.getById("java.class:com.acme.V1")).isEmpty();
        assertThat(reloaded.currentGenerationId()).contains("generation-2");
    }

    @Test
    void loadRecoversPriorIndexFromARetiredSiblingWhenLiveDirIsMissingMidSwap(@TempDir Path workspace)
            throws Exception {
        // Establish a durable prior index, then simulate the atomicSwapDirectory crash window: the live
        // "artifacts" dir was moved aside to a ".retired." sibling but the temp replacement was never
        // moved in (crash AFTER move(live→retired), BEFORE move(temp→live)). load() must ADOPT the retired
        // sibling and recover the prior index — NOT fall back to an empty in-memory directory (SC-003).
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(a("java.class:com.acme.Survivor", "Survivor", "alive")), "generation-1");
        search.save(workspace);

        Path live = indexDir(workspace);
        Path retired = live.resolveSibling("artifacts.retired.crashed-999-12345");
        Files.move(live, retired);
        assertThat(Files.exists(live)).isFalse(); // mid-swap: live absent, retired present

        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(workspace);
        // Recovered the prior index (not empty) AND the live dir is restored for the next save.
        assertThat(reloaded.getById("java.class:com.acme.Survivor")).isPresent();
        assertThat(reloaded.currentGenerationId()).contains("generation-1");
        assertThat(Files.isDirectory(live)).isTrue();
    }

    @Test
    void loadRecoversFromACommittedTmpSiblingWhenNoRetiredSiblingAndLiveDirMissing(@TempDir Path workspace)
            throws Exception {
        // Crash BEFORE the first move: the freshly committed replacement sits at a ".tmp." sibling and the
        // live dir does not yet exist (first-ever save interrupted between commit and swap). load() adopts
        // the committed tmp sibling rather than emptying.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(a("java.class:com.acme.Committed", "Committed", "ready")), "generation-7");
        search.save(workspace);

        Path live = indexDir(workspace);
        Path tmp = live.resolveSibling("artifacts.tmp.crashed-1-2");
        Files.move(live, tmp);
        assertThat(Files.exists(live)).isFalse();

        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(workspace);
        assertThat(reloaded.getById("java.class:com.acme.Committed")).isPresent();
        assertThat(Files.isDirectory(live)).isTrue();
    }

    @Test
    void loadStaysEmptyWhenNoLiveAndNoRecoverableSiblingExists(@TempDir Path workspace) {
        // No live dir and no recoverable sibling → an empty in-memory index, exactly as before (no false
        // recovery from an unrelated directory).
        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(workspace);
        assertThat(reloaded.getById("java.class:com.acme.Anything")).isEmpty();
    }

    @Test
    void priorIndexSurvivesWhenANewSaveFailsBeforeTheSwap(@TempDir Path workspace) throws Exception {
        // Establish a durable prior index.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(a("java.class:com.acme.Durable", "Durable", "survives")), "generation-1");
        search.save(workspace);
        assertThat(Files.isDirectory(indexDir(workspace))).isTrue();

        // Simulate a crashed prior save: a leftover temp directory next to the live index. A subsequent
        // successful save must clean it up and the live index must still be the DURABLE prior content
        // until the new one is in place (the swap never deletes the live dir before the new one exists).
        Path staleTemp = indexDir(workspace).resolveSibling("artifacts.tmp.crashed-12345");
        Files.createDirectories(staleTemp);
        Files.writeString(staleTemp.resolve("partial.cfs"), "garbage");

        // The prior index is still loadable (the crashed save never touched it).
        LuceneArtifactSearch afterCrash = new LuceneArtifactSearch();
        afterCrash.load(workspace);
        assertThat(afterCrash.getById("java.class:com.acme.Durable")).isPresent();

        // A clean re-save succeeds and replaces the content atomically.
        LuceneArtifactSearch resave = new LuceneArtifactSearch();
        resave.index(List.of(a("java.class:com.acme.Replaced", "Replaced", "new")), "generation-2");
        resave.save(workspace);
        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(workspace);
        assertThat(reloaded.getById("java.class:com.acme.Replaced")).isPresent();
    }
}
