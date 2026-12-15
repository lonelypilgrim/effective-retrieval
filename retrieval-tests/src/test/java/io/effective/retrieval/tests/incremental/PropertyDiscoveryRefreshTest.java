package io.effective.retrieval.tests.incremental;

import static io.effective.retrieval.tests.incremental.IncrementalOracleHarness.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.IndexingAbort;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexAttemptFailure;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.plugin.properties.PropertiesRetrievalPlugin;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PropertyDiscoveryRefreshTest {
    private static final String ID = "config.property:engine.size";
    private static final String PROFILE = "retrieval-profile.yml";
    private static final String FIRST = "conf/a.properties";
    private static final String SECOND = "src/main/resources/default.properties";
    private static final String RISK = "migration.risk";
    private static final String VALUE = "engine.size=large\n";
    private static final String BASE = "engine.size=small\njava.version=11\n";
    @TempDir Path root;
    @TempDir Path comparisons;

    private Path write(String name, String text) throws IOException {
        Path file = root.resolve(name);
        Files.createDirectories(file.getParent());
        return Files.writeString(file,text);
    }

    private static List<RetrievalPlugin> plugins() {
        return List.of(new PropertiesRetrievalPlugin());
    }

    private IndexingManifest refresh() throws IOException {
        var result = index(root,plugins());
        var fresh = Files.createTempDirectory(comparisons,"clean");
        copyTreeExcludingWorkspace(root,fresh);
        index(fresh,plugins());
        assertThat(capture(root)).isEqualTo(capture(fresh));
        assertThat(captureServedGenExcluded(root)).isEqualTo(captureServedGenExcluded(fresh));
        assertThat(servedCommitGeneration(root)).isEqualTo(result.generationId());
        assertThat(result.diagnostics()).noneMatch(d -> "index.extractor_failed".equals(d.code()));
        return result;
    }

    private void checkWinner(String path, String value, int occurrences) {
        var graph = capture(root);
        var winner = graph.artifactsById().get(ID);
        assertThat(winner.sourceLocation()).isEqualTo(path);
        assertThat(winner.fields()).containsEntry("value",value);
        assertThat(winner.evidence()).hasSize(occurrences);
        assertThat(captureServedGenExcluded(root).get(ID).sourceLocation()).isEqualTo(path);
    }

    private void checkRisk(String source, int occurrences) {
        var data = capture(root);
        var risks = data.artifactsById().values().stream().filter(a -> a.kind().equals(RISK)).toList();
        assertThat(risks).singleElement().satisfies(risk -> {
            assertThat(risk.sourceLocation()).isEqualTo(source);
            assertThat(risk.evidence()).hasSize(occurrences);
        });
        assertThat(data.linksByKey().values()).filteredOn(l -> l.type().equals("has_risk")).singleElement()
                .satisfies(link -> {
                    assertThat(link.sourceId()).isEqualTo("config.property:java.version");
                    assertThat(link.targetId()).isEqualTo(risks.getFirst().id());
                });
    }

    @Test
    void contentEditsUseCachedOccurrencesWithoutChangingCollisionRules() throws Exception {
        write(FIRST,VALUE+"java.version=8\n");
        write(SECOND,BASE);
        refresh();
        checkWinner(FIRST,"large",2);
        checkRisk(FIRST,2);
        write(SECOND,"engine.size=medium\njava.version=12\n");
        assertThat(runType(refresh())).isEqualTo(RunType.INCREMENTAL_REINDEX);
        checkWinner(FIRST,"large",2);
        checkRisk(FIRST,2);
        write(FIRST,"different=ok\n");
        assertThat(runType(refresh())).isEqualTo(RunType.INCREMENTAL_REINDEX);
        checkWinner(SECOND,"medium",1);
        checkRisk(SECOND,1);
        write(FIRST,VALUE);
        assertThat(runType(refresh())).isEqualTo(RunType.INCREMENTAL_REINDEX);
        checkWinner(FIRST,"large",2);
        checkRisk(SECOND,1);
        write(SECOND,"standalone.flag");
        assertThat(runType(refresh())).isEqualTo(RunType.INCREMENTAL_REINDEX);
        checkWinner(FIRST,"large",1);
        assertThat(capture(root).linksByKey()).isEmpty();
        assertThat(capture(root).artifactsById().values()).noneMatch(a -> a.kind().equals(RISK));
    }

    @Test
    void createNoOpMoveAcrossScopeAndDeleteAreConsistentWithCleanBuilds() throws Exception {
        write(SECOND,"keep=yes\n");
        refresh();
        assertThat(capture(root).artifactsById()).doesNotContainKey(ID);
        Path added = write(FIRST,VALUE);
        var created = refresh();
        assertThat(runType(created)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        checkWinner(FIRST,"large",1);
        // A no-op retains every diagnostic from the prior build, including its fallback reason.
        var same = refresh();
        assertThat(same.diagnostics().getLast().code()).isEqualTo(IndexDiagnosticCodes.INCREMENTAL_NOOP);
        assertThat(same.generationId()).isEqualTo(created.generationId());
        Path renamed = Files.move(added,root.resolve("flat.properties"));
        refresh();
        checkWinner("flat.properties","large",1);
        var below = Files.createDirectories(root.resolve("conf/deep")).resolve("out.properties");
        Files.move(renamed,below);
        refresh();
        assertThat(capture(root).artifactsById()).doesNotContainKey(ID);
        Files.move(below,added);
        refresh();
        checkWinner(FIRST,"large",1);
        Files.delete(added);
        refresh();
        assertThat(captureServedGenExcluded(root)).doesNotContainKey(ID);
    }

    @Test
    void noProfileAndAnEmptyProfileHaveDifferentIndexInputs() throws Exception {
        write(SECOND,BASE);
        write(FIRST,VALUE);
        refresh();
        checkWinner(FIRST,"large",2);
        var profile = write(PROFILE,"{}\n");
        assertThat(runType(refresh())).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        checkWinner(SECOND,"small",1);
        for (String restricted : List.of("sourceRoots:\n  resource.main: [src/main/resources]",
                "pluginSettings:\n  properties:\n    roots: [src/main/resources]",
                "sourceRoots: [", "sourceRoots:\n  resource.main: 42", "include: ['**/*.properties']")) {
            write(PROFILE,restricted);
            refresh();
            checkWinner(SECOND,"small",1);
        }
        write(PROFILE,"pluginSettings:\n  properties:\n    roots: [missing]");
        refresh();
        assertThat(capture(root).artifactsById()).doesNotContainKey(ID);
        write(PROFILE,"pluginSettings:\n  properties:\n    roots: [conf]");
        refresh();
        checkWinner(FIRST,"large",1);
        Files.delete(profile);
        refresh();
        checkWinner(FIRST,"large",2);
    }

    @Test
    void aNonPropertyEntryCanChangeTheDirectoryBudget() throws Exception {
        write(FIRST,VALUE);
        write(SECOND,"retained=yes");
        for (int i=0;i<4095;i++) write("conf/"+i,"");
        refresh();
        checkWinner(FIRST,"large",1);
        var extra = write("conf/extra","");
        var limited = refresh();
        assertThat(runType(limited)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(limited.diagnostics()).anyMatch(d -> d.code().equals("properties.discovery_limited"));
        assertThat(capture(root).artifactsById()).doesNotContainKey(ID);
        Files.delete(extra);
        refresh();
        checkWinner(FIRST,"large",1);
    }

    @Test
    void replacingAFileWithAnInTreeLinkCannotKeepAnOldFact() throws Exception {
        Path original = write(FIRST,VALUE);
        write(SECOND,"retained=yes");
        var other = write("ignored/content.txt",VALUE);
        refresh();
        checkWinner(FIRST,"large",1);
        Files.delete(original);
        Files.createSymbolicLink(original,other);
        var result = index(root,plugins());
        assertThat(runType(result)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(capture(root).artifactsById()).doesNotContainKey(ID);
        assertThat(captureServedGenExcluded(root)).doesNotContainKey(ID);
        Files.delete(original);
        write(FIRST,VALUE);
        refresh();
        checkWinner(FIRST,"large",1);
    }

    @Test
    void lineLimitRemainsVisibleUntilAllInputsFitAgain() throws Exception {
        write(FIRST, VALUE + "#\n".repeat(512));
        write(SECOND, "retained=yes");
        var before = refresh();
        assertThat(before.diagnostics()).anyMatch(d -> d.code().equals("properties.discovery_limited"));
        assertThat(capture(root).artifactsById()).doesNotContainKey(ID);
        write(SECOND, "retained=edited");
        var changed = refresh();
        assertThat(changed.diagnostics()).anyMatch(d -> d.code().equals("properties.discovery_limited"));
        assertThat(capture(root).artifactsById()).doesNotContainKey(ID);
        write(FIRST, VALUE + "#\n".repeat(511));
        assertThat(refresh().diagnostics()).noneMatch(d -> d.code().equals("properties.discovery_limited"));
        checkWinner(FIRST, "large", 1);
        write(SECOND, "retained=again");
        assertThat(runType(refresh())).isEqualTo(RunType.INCREMENTAL_REINDEX);
    }

    @Test
    void oversizedTermsCannotInvalidateTheOtherKeysOrReachTheIndex() throws Exception {
        String text = "q".repeat(40960) + "=omitted\n";
        write(FIRST, text + VALUE);
        var indexed = refresh();
        assertThat(indexed.diagnostics()).anyMatch(d -> d.code().equals("properties.malformed"));
        assertThat(indexed.diagnostics().toString()).doesNotContain("omitted", "q".repeat(128));
        checkWinner(FIRST, "large", 1);
        write(FIRST, text + "engine.size=edited\n");
        assertThat(refresh().diagnostics()).anyMatch(d -> d.code().equals("properties.malformed"));
        checkWinner(FIRST, "edited", 1);
        write(FIRST, VALUE);
        assertThat(refresh().diagnostics()).noneMatch(d -> d.code().equals("properties.malformed"));
    }

    @Test
    void planningFailureIsStructuredAndPreservesTheServingGeneration() throws Exception {
        write(FIRST, VALUE);
        var before = refresh();
        var committed = capture(root);
        write(FIRST, "engine.size=changed\n");
        var unstable = new PropertiesRetrievalPlugin() {
            @Override public String indexInputFingerprint(ProjectProfile profile) {
                throw new IndexingAbort(new Diagnostic("properties.discovery_changed",
                        DiagnosticSeverity.ERROR, "inventory unavailable", List.of(), null, List.of(),
                        "retry", "placeholder", "properties", java.util.Map.of()));
            }
        };
        var search = new LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(root));
        var graph = new GraphSnapshotStore();
        var store = new IndexingManifestStore();
        var coordinator = new IndexingCoordinator(search, graph, store, List.of(unstable));
        var service = new RetrievalService(coordinator, search, new GraphTraversalService(), graph, store, root);
        try {
            var result = service.indexProject(root);
            assertThat(result.freshness()).isEqualTo("FAILED");
            assertThat(result.graphGenerationId()).isEqualTo(before.generationId());
            assertThat(result.artifactGenerationId()).isEqualTo(before.generationId());
            assertThat(result.diagnostics()).anySatisfy(d -> {
                assertThat(d.code()).isEqualTo("properties.discovery_changed");
                assertThat(d.generationId()).isNotBlank().isNotEqualTo("placeholder");
                assertThat(d.producer()).isEqualTo("properties");
            });
            assertThat(capture(root)).isEqualTo(committed);
            assertThat(servedCommitGeneration(root)).isEqualTo(before.generationId());
        } finally {
            service.release();
        }
        refresh();
        checkWinner(FIRST, "changed", 1);
    }

    @Test
    void failedReadAfterSuccessfulInventoryDoesNotReplacePriorGeneration() throws Exception {
        var file = write(FIRST,VALUE);
        write(SECOND,"retained=yes");
        var before = refresh();
        var committed = capture(root);
        write(FIRST,"engine.size=changed\n");
        var injected = new AtomicBoolean();
        var unstable = new PropertiesRetrievalPlugin() {
            @Override public List<ArtifactExtractor> artifactExtractors() {
                var delegate = super.artifactExtractors().getFirst();
                return List.of((path,context) -> {
                    context.setSecretSkip(relative -> {
                        if (relative.equals(FIRST)) {
                            try { Files.delete(file); }
                            catch (IOException ex) { throw new UncheckedIOException(ex); }
                            injected.set(true);
                        }
                        return false;
                    });
                    return delegate.extract(path,context);
                });
            }
        };
        assertThatThrownBy(() -> index(root,List.of(unstable))).isInstanceOf(IndexAttemptFailure.class);
        assertThat(injected).isTrue();
        assertThat(capture(root)).isEqualTo(committed);
        assertThat(servedCommitGeneration(root)).isEqualTo(before.generationId());
        write(FIRST,"engine.size=changed\n");
        refresh();
        checkWinner(FIRST,"changed",1);
    }

    @Test
    void changedInventoryBetweenPhasesCannotReplaceServingFacts() throws Exception {
        write(FIRST,VALUE);
        write(SECOND,"retained=yes");
        var original = refresh();
        var committed = capture(root);
        write(FIRST,"engine.size=after\n");
        var injected = new AtomicBoolean();
        var unstable = new PropertiesRetrievalPlugin() {
            @Override public List<ArtifactExtractor> artifactExtractors() {
                var delegate = super.artifactExtractors().getFirst();
                return List.of((path,context) -> {
                    try { write("conf/surprise.properties","new=entry"); }
                    catch (IOException ex) { throw new UncheckedIOException(ex); }
                    injected.set(true);
                    return delegate.extract(path,context);
                });
            }
        };
        assertThatThrownBy(() -> index(root,List.of(unstable))).isInstanceOf(IndexAttemptFailure.class);
        assertThat(injected).isTrue();
        assertThat(capture(root)).isEqualTo(committed);
        assertThat(servedCommitGeneration(root)).isEqualTo(original.generationId());
        Files.delete(root.resolve("conf/surprise.properties"));
        refresh();
        checkWinner(FIRST,"after",1);
    }
}
