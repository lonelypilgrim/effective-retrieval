package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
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
import static org.assertj.core.api.Assertions.tuple;

/**
 * Feature 067 — end-to-end proof that the activated properties + tests-junit plugins (discovered via
 * the real {@code ServiceLoader<RetrievalPlugin>} set) flow through {@link IndexingCoordinator} into
 * the graph snapshot, emitting correct artifacts AND both new link types: a {@code tests} link
 * (test.junit.method → the java.method it covers, resolved against java-source's artifacts) and a
 * {@code configures} link (config.property → the java.class its key segment names).
 */
class PropertiesJUnitActivationRuntimeTest {

    @TempDir
    Path projectRoot;

    @Test
    void activatesBothPluginsEndToEndIncludingTestsAndConfiguresLinks() throws IOException {
        write("src/main/java/com/acme/Foo.java",
                "package com.acme;\npublic class Foo {\n    public void bar() {}\n}\n");
        write("src/main/resources/app.properties", "# config\nfoo.timeout=30\n");
        write("src/test/java/com/acme/FooTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class FooTest {\n    @Test\n    void bar() {}\n}\n");

        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        IndexingManifest manifest = new IndexingCoordinator(
                new LuceneArtifactSearch(),
                new GraphSnapshotStore(),
                new IndexingManifestStore(),
                plugins).index(projectRoot);

        assertThat(manifest.kindCounts()).containsKeys("config.property", "test.junit.method");

        var snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        assertThat(snapshot.artifacts()).extracting(Artifact::id)
                .contains("config.property:foo.timeout", "test.junit.method:com.acme.FooTest#bar");

        // tests link: FooTest#bar resolves by convention to the production method Foo.bar().
        assertThat(snapshot.linksFrom("test.junit.method:com.acme.FooTest#bar"))
                .extracting(Link::type, Link::targetId)
                .contains(tuple("tests", "java.method:com.acme.Foo#bar()"));

        // configures link: the "foo" key segment names the java.class Foo.
        assertThat(snapshot.linksFrom("config.property:foo.timeout"))
                .extracting(Link::type, Link::targetId)
                .contains(tuple("configures", "java.class:com.acme.Foo"));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
