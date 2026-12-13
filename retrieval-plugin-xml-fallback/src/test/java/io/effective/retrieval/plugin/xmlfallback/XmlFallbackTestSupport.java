package io.effective.retrieval.plugin.xmlfallback;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class XmlFallbackTestSupport {

    private XmlFallbackTestSupport() {
    }

    static void copyResource(Path projectRoot, String resourceName, String targetRelative) throws IOException {
        Path source = Path.of("src/test/resources/xmlfallback", resourceName);
        Path target = projectRoot.resolve(targetRelative);
        Files.createDirectories(target.getParent());
        Files.copy(source, target);
    }

    static ProjectProfile profile(List<String> files) {
        return profile(files, Map.of());
    }

    static ProjectProfile profile(List<String> files, Map<String, Object> extraSettings) {
        Map<String, Object> settings = new LinkedHashMap<>(extraSettings);
        settings.put("files", files);
        Map<String, Object> pluginSettings = Map.of("xml-fallback", settings);
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(), pluginSettings, List.of(),
                Map.of(), "profile-hash-1");
    }

    static ProjectProfile profileWithSettings(Map<String, Object> xmlFallbackBlock) {
        Map<String, Object> pluginSettings = Map.of("xml-fallback", xmlFallbackBlock);
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(), pluginSettings, List.of(),
                Map.of(), "profile-hash-1");
    }

    record ExtractResult(List<Artifact> artifacts, List<Diagnostic> diagnostics) {
    }

    static ExtractResult extractAll(Path projectRoot, ProjectProfile profile) {
        XmlFallbackArtifactExtractor extractor = new XmlFallbackArtifactExtractor();
        List<Diagnostic> sink = new ArrayList<>();
        List<Artifact> artifacts = extractor.extract(projectRoot, profile, p -> true, sink::add);
        return new ExtractResult(artifacts, sink);
    }

    static List<Diagnostic> extract(Path projectRoot, ProjectProfile profile) {
        return extractAll(projectRoot, profile).diagnostics();
    }

    static String readResource(String name) throws IOException {
        return Files.readString(Path.of("src/test/resources/xmlfallback", name), StandardCharsets.UTF_8);
    }
}
