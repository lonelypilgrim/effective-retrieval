package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor;
import io.effective.retrieval.plugin.jpa.JpaEntityExtractor;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Test support — assembles the FULL cross-plugin artifact set for one fixture tree by driving the REAL
 * java-source (java.interface/java.method), jpa-hibernate (jpa.entity), and spring-data-jpa
 * (springdata.repository) extractors, exactly as the runtime coordinator would. The link extractor then
 * consumes this combined snapshot, mirroring {@code LinkContext.artifacts()}.
 */
final class SpringDataFixtureArtifacts {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures");

    private SpringDataFixtureArtifacts() {
    }

    static List<Artifact> allFor(String fixture) {
        Path root = FIXTURES.resolve(fixture);
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.addAll(new JavaSourceArtifactExtractor().extract(root));
        artifacts.addAll(new JpaEntityExtractor().extract(root));
        artifacts.addAll(new SpringDataRepositoryExtractor().extract(root));
        return artifacts;
    }
}
