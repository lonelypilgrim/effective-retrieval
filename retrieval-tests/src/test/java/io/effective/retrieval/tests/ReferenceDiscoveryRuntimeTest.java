package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.TestReferences;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.coverage.TestReferenceEvidence;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class ReferenceDiscoveryRuntimeTest {
    @TempDir Path root;
    static final String ID = "java.class:a.Subject";

    private void write(String path, String body) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file,body);
    }

    private GraphSnapshot index(boolean enabled) throws IOException {
        return index(enabled, true);
    }

    private GraphSnapshot index(boolean enabled, boolean nested) throws IOException {
        write("retrieval-profile.yml","sourceRoots:\n  java.source: [ main ]\n  java.test: [ checks ]\n"
                + "pluginSettings:\n  java-source:\n    referencesType: " + enabled + "\n");
        write("main/a/Subject.java","package a;\npublic class Subject {\n public static void run() {}\n}\n");
        write("main/a/Production.java","package a;\nclass Production { Subject field; }\n");
        String header = "package b;\nimport org.junit.jupiter.api.Test;\nimport a.Subject;\n";
        write("checks/b/Field.java",header+"class Field {\n Subject field;\n @Test void unrelated() {}\n}\n");
        write("checks/b/Outer.java",header+"class Outer {\n " + (nested ? "@org.junit.jupiter.api.Nested " : "") + "class Inner {\n"
                +"  Subject field;\n  @Test void nested() {}\n }\n}\n");
        write("checks/b/Call.java",header+"class Call {\n @Test void actual() { Subject.run(); }\n}\n");
        write("checks/b/Helper.java",header+"class Helper {\n Subject field;\n}\n"
                +"class Neighbour {\n @Test void other() {}\n}\n");
        write("checks/b/Unused.java",header+"class Unused {\n @Test void unused() {}\n}\n");
        write("src/test/java/b/Decoy.java",header+"class Decoy {\n @Test void decoy() { Subject.run(); }\n}\n");
        var plugins = ServiceLoader.load(RetrievalPlugin.class).stream().map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(),new GraphSnapshotStore(),
                new IndexingManifestStore(),plugins).index(root);
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
    }

    @Test
    void registeredJavaAndJUnitProducersAndCustomRootProveThreeUsesAndOnlyOneCall() throws IOException {
        GraphSnapshot graph = index(true);
        assertThat(graph.artifacts()).extracting(Artifact::id)
                .contains("test.junit.method:b.Outer.Inner#nested","test.junit.method:b.Neighbour#other")
                .noneMatch(id -> id.contains("Decoy"));
        assertThat(graph.linksTo(ID)).extracting(Link::sourceId)
                .contains("java.class:b.Helper","java.class:b.Unused","java.class:a.Production");
        var before = new TestCoverageReadModel().coverage(graph,ID);
        var refs = TestReferenceEvidence.discover(graph,List.of(ID));
        assertThat(refs).isNotNull();
        assertThat(refs.partial()).isFalse();
        assertThat(refs.items()).extracting(TestReferences.Item::testClass)
                .containsExactly("b.Call","b.Field","b.Outer");
        assertThat(refs.items()).extracting(TestReferences.Item::lineStart).containsExactly(5,5,6);
        assertThat(refs.items()).extracting(TestReferences.Item::ownerId)
                .containsExactly("test.junit.method:b.Call#actual","test.junit.method:b.Field#unrelated",
                        "test.junit.method:b.Outer.Inner#nested");
        assertThat(refs.items().getLast().sourceId()).isEqualTo("java.class:b.Outer.Inner");
        assertThat(refs.items()).allSatisfy(row -> {
            assertThat(row.sourcePath()).startsWith("checks/b/");
            assertThat(row.producer()).isEqualTo("java-source");
            assertThat(row.lineEnd()).isEqualTo(row.lineStart());
            assertThat(Files.readAllLines(root.resolve(row.sourcePath())).get(row.lineStart()-1))
                    .contains("Subject");
        });
        assertThat(new TestCoverageReadModel().coverage(graph,ID)).isEqualTo(before);
        assertThat(before.notes().callEvidenceCount()).isOne();
        assertThat(before.entries()).singleElement().satisfies(row -> {
            assertThat(row.targetId()).isEqualTo("test.junit.method:b.Call#actual");
            assertThat(row.evidence()).isEqualTo("call-evidence");
        });
    }

    @Test
    void memberWithoutNestedDoesNotGrantRunnableOwnership() throws IOException {
        GraphSnapshot graph = index(true, false);
        assertThat(graph.artifacts()).extracting(Artifact::id)
                .contains("java.method:b.Outer.Inner#nested()")
                .doesNotContain("test.junit.method:b.Outer#nested", "test.junit.method:b.Outer.Inner#nested");
        var evidence = TestReferenceEvidence.discover(graph,List.of(ID));
        assertThat(evidence).isNotNull();
        assertThat(evidence.items()).extracting(TestReferences.Item::testClass)
                .containsExactly("b.Call","b.Field");
        assertThat(evidence.items()).extracting(TestReferences.Item::ownerId)
                .containsExactly("test.junit.method:b.Call#actual","test.junit.method:b.Field#unrelated");
    }

    @Test
    void producerDisabledDoesNotAffectRealCalls() throws IOException {
        GraphSnapshot graph = index(false);
        assertThat(graph.linksTo(ID)).extracting(Link::type).doesNotContain("references_type");
        assertThat(TestReferenceEvidence.discover(graph,List.of(ID))).isNull();
        assertThat(new TestCoverageReadModel().coverage(graph,ID).notes().callEvidenceCount()).isOne();
    }
}
