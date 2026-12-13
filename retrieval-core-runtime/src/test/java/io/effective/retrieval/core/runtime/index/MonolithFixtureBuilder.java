package io.effective.retrieval.core.runtime.index;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public final class MonolithFixtureBuilder {
    private final Path projectRoot;
    private final Set<String> modules = new LinkedHashSet<>();
    private final Map<String, String> files = new LinkedHashMap<>();

    private MonolithFixtureBuilder(Path projectRoot) {
        this.projectRoot = projectRoot;
    }

    public static MonolithFixtureBuilder at(Path projectRoot) {
        return new MonolithFixtureBuilder(projectRoot);
    }

    public MonolithFixtureBuilder module(String modulePath) {
        requireRelativePath(modulePath, "modulePath");
        modules.add(modulePath);
        return this;
    }

    public MonolithFixtureBuilder mainJava(String modulePath, String relativeJavaPath, String source) {
        module(modulePath);
        requireRelativePath(relativeJavaPath, "relativeJavaPath");
        files.put(modulePath + "/src/main/java/" + relativeJavaPath, source);
        return this;
    }

    public MonolithFixtureBuilder testJava(String modulePath, String relativeJavaPath, String source) {
        module(modulePath);
        requireRelativePath(relativeJavaPath, "relativeJavaPath");
        files.put(modulePath + "/src/test/java/" + relativeJavaPath, source);
        return this;
    }

    public MonolithFixtureBuilder mainResource(String modulePath, String relativeResourcePath, String content) {
        module(modulePath);
        requireRelativePath(relativeResourcePath, "relativeResourcePath");
        files.put(modulePath + "/src/main/resources/" + relativeResourcePath, content);
        return this;
    }

    public MonolithFixtureBuilder testResource(String modulePath, String relativeResourcePath, String content) {
        module(modulePath);
        requireRelativePath(relativeResourcePath, "relativeResourcePath");
        files.put(modulePath + "/src/test/resources/" + relativeResourcePath, content);
        return this;
    }

    public Path build() throws IOException {
        Files.createDirectories(projectRoot);
        write(projectRoot.resolve("pom.xml"), rootPom());
        for (String module : modules) {
            Path moduleRoot = projectRoot.resolve(module);
            Files.createDirectories(moduleRoot);
            write(moduleRoot.resolve("pom.xml"), modulePom(module));
        }
        for (Map.Entry<String, String> entry : files.entrySet()) {
            write(projectRoot.resolve(entry.getKey()), entry.getValue());
        }
        return projectRoot;
    }

    public Path root() {
        return projectRoot;
    }

    public Path moduleRoot(String modulePath) {
        requireRelativePath(modulePath, "modulePath");
        return projectRoot.resolve(modulePath);
    }

    public Path mainJavaRoot(String modulePath) {
        return moduleRoot(modulePath).resolve("src/main/java");
    }

    public Path mainResourceRoot(String modulePath) {
        return moduleRoot(modulePath).resolve("src/main/resources");
    }

    private String rootPom() {
        StringBuilder xml = new StringBuilder();
        xml.append("""
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>fixture</groupId>
                  <artifactId>synthetic-monolith</artifactId>
                  <version>1.0.0</version>
                  <packaging>pom</packaging>
                  <modules>
                """);
        for (String module : modules) {
            xml.append("    <module>").append(module).append("</module>\n");
        }
        xml.append("""
                  </modules>
                </project>
                """);
        return xml.toString();
    }

    private String modulePom(String modulePath) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
                  <modelVersion>4.0.0</modelVersion>
                  <parent>
                    <groupId>fixture</groupId>
                    <artifactId>synthetic-monolith</artifactId>
                    <version>1.0.0</version>
                  </parent>
                  <artifactId>%s</artifactId>
                </project>
                """.formatted(artifactId(modulePath));
    }

    private String artifactId(String modulePath) {
        int lastSlash = modulePath.lastIndexOf('/');
        return lastSlash >= 0 ? modulePath.substring(lastSlash + 1) : modulePath;
    }

    private void write(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content == null ? "" : content);
    }

    private void requireRelativePath(String path, String name) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        Path parsed = Path.of(path);
        if (parsed.isAbsolute() || path.contains("..")) {
            throw new IllegalArgumentException(name + " must stay under the fixture root");
        }
    }
}
