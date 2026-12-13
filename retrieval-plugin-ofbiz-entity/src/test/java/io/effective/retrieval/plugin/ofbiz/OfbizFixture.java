package io.effective.retrieval.plugin.ofbiz;

import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Feature 256 — the plugin-local test harness. Writes named classpath fixtures into a {@code @TempDir}
 * project root (entitymodel XML under a resources dir; Java {@code .java.txt} fixtures de-suffixed to
 * {@code .java} under a source dir) and builds {@link ExtractionContext}/{@link LinkContext} the same
 * way the MyBatis plugin tests do.
 */
final class OfbizFixture {

    private final Path projectRoot;

    private OfbizFixture(Path projectRoot) {
        this.projectRoot = projectRoot;
    }

    static OfbizFixture at(Path projectRoot) {
        return new OfbizFixture(projectRoot);
    }

    Path projectRoot() {
        return projectRoot;
    }

    /** Copy a classpath resource verbatim to {@code relativePath} under the project root. */
    OfbizFixture writeResource(String resourceName, String relativePath) {
        write(relativePath, readResource(resourceName));
        return this;
    }

    /**
     * Copy a {@code <name>.java.txt} classpath fixture to {@code src/main/java/<pkgPath>/<name>.java}.
     * The fixture's declared package determines the directory so JavaParser FQCN reconstruction works.
     */
    OfbizFixture writeJava(String fixtureName) {
        String content = readResource(fixtureName + ".java.txt");
        String pkg = packageOf(content);
        String className = fixtureName;
        String dir = "src/main/java/" + (pkg.isEmpty() ? "" : pkg.replace('.', '/') + "/");
        write(dir + className + ".java", content);
        return this;
    }

    /** Write arbitrary text content to {@code relativePath} under the project root. */
    OfbizFixture write(String relativePath, String content) {
        Path target = projectRoot.resolve(relativePath);
        try {
            Files.createDirectories(target.getParent());
            Files.writeString(target, content, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return this;
    }

    ProjectProfile profile() {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "test");
    }

    ProjectProfile profileWithSettings(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), pluginSettings, List.of(),
                Map.of(), "test");
    }

    ExtractionContext extractionContext() {
        return new ExtractionContext(profile(), lookupNotExpected());
    }

    ExtractionContext extractionContext(ProjectProfile profile) {
        return new ExtractionContext(profile, lookupNotExpected());
    }

    LinkContext linkContext(List<Artifact> artifacts) {
        return new LinkContext(profile(), lookupNotExpected(), artifacts, LinkExtractionScope.PROJECT_WIDE);
    }

    LinkContext linkContext(ProjectProfile profile, List<Artifact> artifacts) {
        return new LinkContext(profile, lookupNotExpected(), artifacts, LinkExtractionScope.PROJECT_WIDE);
    }

    private static ArtifactLookup lookupNotExpected() {
        return query -> {
            throw new AssertionError("Artifact lookup was not expected for ofbiz-entity plugin tests");
        };
    }

    private static String readResource(String resourceName) {
        try (InputStream in = OfbizFixture.class.getClassLoader().getResourceAsStream(resourceName)) {
            if (in == null) {
                throw new IllegalStateException("Missing test resource: " + resourceName);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static String packageOf(String javaSource) {
        for (String line : javaSource.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("package ")) {
                return trimmed.substring("package ".length()).replace(";", "").trim();
            }
        }
        return "";
    }
}
