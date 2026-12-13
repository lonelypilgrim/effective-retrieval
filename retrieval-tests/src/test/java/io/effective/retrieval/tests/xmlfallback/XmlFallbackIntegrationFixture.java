package io.effective.retrieval.tests.xmlfallback;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;

final class XmlFallbackIntegrationFixture {

    private XmlFallbackIntegrationFixture() {
    }

    static RetrievalService indexWithXmlFallback(Path projectRoot, List<String> globs) throws IOException {
        writeProfile(projectRoot, globs);
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
        service.indexProject(projectRoot);
        return service;
    }

    static void copyClasspathResource(Path projectRoot, String resourcePath, String targetRelative)
            throws IOException {
        Path source = Path.of("src/test/resources", resourcePath);
        Path target = projectRoot.resolve(targetRelative);
        Files.createDirectories(target.getParent());
        Files.copy(source, target);
    }

    static void writeProfile(Path projectRoot, List<String> globs) throws IOException {
        StringBuilder yaml = new StringBuilder("pluginSettings:\n  xml-fallback:\n    files:\n");
        for (String glob : globs) {
            yaml.append("      - \"").append(glob).append("\"\n");
        }
        Files.writeString(projectRoot.resolve("retrieval-profile.yml"), yaml.toString());
    }
}
