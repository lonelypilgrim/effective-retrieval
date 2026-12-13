package io.effective.retrieval.tests.structural;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;

/**
 * Feature 272 (Increment 2) — shared structural-search integration fixture. Indexes a real
 * Java-source + properties corpus through the PRODUCTION {@link RetrievalRuntimeFactory} path (which
 * installs the structural-attribute projection AND the registry), then serves a {@link RetrievalService}
 * whose {@code structuralSearch} validates + compiles + ranks + discloses end-to-end. Using the factory
 * (not a hand-wired {@code LuceneArtifactSearch}) is mandatory: only the factory threads the projection.
 */
final class StructuralSearchFixture {

    private StructuralSearchFixture() {
    }

    static RetrievalService indexAndServe(Path projectRoot) {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
        service.indexProject(projectRoot);
        return service;
    }

    static void write(Path projectRoot, String relativePath, String content) throws IOException {
        Path target = projectRoot.resolve(relativePath);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content);
    }
}
