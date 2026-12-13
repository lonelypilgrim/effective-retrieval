package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

final class JavaCallLinkTestFixtures {
    private JavaCallLinkTestFixtures() {
    }

    static ProjectProfile profile(Path project, Map<String, List<String>> sourceRoots) {
        return new ProjectProfile("test", project, List.of(), List.of("target/**"), Map.of(), List.of(),
                sourceRoots, "test-generation");
    }

    static JavaSourceExtractionResult artifacts(Path project, ProjectProfile profile) {
        return new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile);
    }

    static LinkContext linkContext(ProjectProfile profile, List<Artifact> artifacts) {
        return new LinkContext(profile, query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }

    static Path write(Path project, String relativePath, String source) throws IOException {
        Path file = project.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        return file;
    }

    static Artifact artifact(String id, String kind, String name, String qualifiedName, Map<String, Object> fields) {
        Evidence evidence = new Evidence("test", "src/main/java/Test.java", 1, 1, name, "test",
                Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qualifiedName, "summary " + name, qualifiedName,
                "src/main/java/Test.java:L1-L1", fields, "test", "test-generation", List.of(evidence));
    }

    static Link link(List<Link> links, String sourceId, String targetId) {
        return links.stream()
                .filter(link -> link.sourceId().equals(sourceId))
                .filter(link -> link.targetId().equals(targetId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing link " + sourceId + " -> " + targetId));
    }
}
