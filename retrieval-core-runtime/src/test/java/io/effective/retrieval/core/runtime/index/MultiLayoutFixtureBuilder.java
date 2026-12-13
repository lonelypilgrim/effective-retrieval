package io.effective.retrieval.core.runtime.index;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

final class MultiLayoutFixtureBuilder {
    private final Path projectRoot;

    private MultiLayoutFixtureBuilder(Path projectRoot) {
        this.projectRoot = projectRoot;
    }

    static MultiLayoutFixtureBuilder at(Path projectRoot) {
        return new MultiLayoutFixtureBuilder(projectRoot);
    }

    MultiLayoutFixtureBuilder settingsGradle(String content) throws IOException {
        write("settings.gradle", content);
        return this;
    }

    MultiLayoutFixtureBuilder settingsGradleKts(String content) throws IOException {
        write("settings.gradle.kts", content);
        return this;
    }

    MultiLayoutFixtureBuilder gradleMainJava(String projectPath, String relativeJavaPath, String source)
            throws IOException {
        requireRelative(projectPath, "projectPath");
        requireRelative(relativeJavaPath, "relativeJavaPath");
        write(projectPath + "/src/main/java/" + relativeJavaPath, source);
        return this;
    }

    MultiLayoutFixtureBuilder gradleMainResource(String projectPath, String relativeResourcePath, String content)
            throws IOException {
        requireRelative(projectPath, "projectPath");
        requireRelative(relativeResourcePath, "relativeResourcePath");
        write(projectPath + "/src/main/resources/" + relativeResourcePath, content);
        return this;
    }

    MultiLayoutFixtureBuilder componentMainJava(
            String container,
            String component,
            String relativeJavaPath,
            String source
    ) throws IOException {
        requireRelative(container, "container");
        requireRelative(component, "component");
        requireRelative(relativeJavaPath, "relativeJavaPath");
        write(container + "/" + component + "/src/main/java/" + relativeJavaPath, source);
        return this;
    }

    MultiLayoutFixtureBuilder componentMainResource(
            String container,
            String component,
            String relativeResourcePath,
            String content
    ) throws IOException {
        requireRelative(container, "container");
        requireRelative(component, "component");
        requireRelative(relativeResourcePath, "relativeResourcePath");
        write(container + "/" + component + "/src/main/resources/" + relativeResourcePath, content);
        return this;
    }

    /** Feature 349 (FR-010): test-scope conventional directories, which had no builder before. */
    MultiLayoutFixtureBuilder gradleTestJava(String projectPath, String relativeJavaPath, String source)
            throws IOException {
        requireRelative(projectPath, "projectPath");
        requireRelative(relativeJavaPath, "relativeJavaPath");
        write(projectPath + "/src/test/java/" + relativeJavaPath, source);
        return this;
    }

    MultiLayoutFixtureBuilder gradleTestResource(String projectPath, String relativeResourcePath,
            String content) throws IOException {
        requireRelative(projectPath, "projectPath");
        requireRelative(relativeResourcePath, "relativeResourcePath");
        write(projectPath + "/src/test/resources/" + relativeResourcePath, content);
        return this;
    }

    MultiLayoutFixtureBuilder componentTestJava(String container, String component,
            String relativeJavaPath, String source) throws IOException {
        requireRelative(container, "container");
        requireRelative(component, "component");
        requireRelative(relativeJavaPath, "relativeJavaPath");
        write(container + "/" + component + "/src/test/java/" + relativeJavaPath, source);
        return this;
    }

    MultiLayoutFixtureBuilder componentTestResource(String container, String component,
            String relativeResourcePath, String content) throws IOException {
        requireRelative(container, "container");
        requireRelative(component, "component");
        requireRelative(relativeResourcePath, "relativeResourcePath");
        write(container + "/" + component + "/src/test/resources/" + relativeResourcePath, content);
        return this;
    }

    private void write(String relativePath, String content) throws IOException {
        requireRelative(relativePath, "relativePath");
        Path path = projectRoot.resolve(relativePath);
        Files.createDirectories(path.getParent());
        Files.writeString(path, content == null ? "" : content);
    }

    private void requireRelative(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        Path parsed = Path.of(value);
        if (parsed.isAbsolute() || value.contains("..")) {
            throw new IllegalArgumentException(name + " must stay under the fixture root");
        }
    }
}
