package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

final class JpaFixtureProject {
    private JpaFixtureProject() {
    }

    static Path writeJava(Path project, String sourceRoot, String packagePath, String fileName, String source)
            throws IOException {
        Path file = project.resolve(sourceRoot).resolve(packagePath).resolve(fileName);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        return file;
    }

    static Path writeHibernateMapping(Path project, String relativePath, String xml) throws IOException {
        Path file = project.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, xml);
        return file;
    }

    static ProjectProfile profile(Path project) {
        Map<String, List<String>> sourceRoots = new java.util.LinkedHashMap<>();
        if (Files.exists(project.resolve("src/main/java"))) {
            sourceRoots.put("java", List.of("src/main/java"));
        }
        if (Files.exists(project.resolve("src/test/java"))) {
            sourceRoots.put("tests", List.of("src/test/java"));
        }
        return new ProjectProfile("jpa-test", project, List.of(), List.of(), Map.of(), List.of(),
                sourceRoots, "jpa-test-generation");
    }
}
