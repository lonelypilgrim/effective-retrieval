package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 202 — shared fixture builder for the references_entity tests. Drives the REAL {@code java-source}
 * extractor (so referencing classes carry real {@code returnType}/{@code parameters}/{@code fieldType}/
 * {@code imports}/{@code packageName}) AND the REAL {@code JpaEntityExtractor} (so {@code @Entity} classes
 * become indexed {@code jpa.entity} artifacts), then exposes the merged snapshot as a {@link LinkContext}.
 */
final class JpaUsageFixtureArtifacts {

    private JpaUsageFixtureArtifacts() {
    }

    static void write(Path projectRoot, String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve("src/main/java").resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /** Every {@code java.*} artifact + every {@code jpa.entity} artifact for the fixture project. */
    static List<Artifact> snapshot(Path projectRoot) {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.addAll(new JavaSourceArtifactExtractor().extract(projectRoot));
        artifacts.addAll(new JpaEntityExtractor().extract(projectRoot));
        return artifacts;
    }

    static LinkContext linkContext(Path projectRoot) {
        List<Artifact> artifacts = snapshot(projectRoot);
        ProjectProfile profile = new ProjectProfile("jpa-usage-test", projectRoot, List.of(), List.of(),
                java.util.Map.of(), List.of(), java.util.Map.of(), "jpa-usage-generation");
        return new LinkContext(profile, query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }
}
