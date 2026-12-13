package io.effective.retrieval.plugin.jaxrs;

import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 350 — resolves the Java files this plugin reads, mirroring {@code SpringSourceRoots}.
 *
 * <p>Every candidate is filtered through {@link ExtractionContext#accepts(String)}, which is what
 * makes the artifact extractors {@code PER_FILE_SAFE}: an excluded file produces no artifacts, and
 * an unchanged file's cached artifacts are provably identical to re-extracting it.
 *
 * <p>Feature 349 made the resolver always scan, so a repository whose build files sit one directory
 * down no longer resolves zero roots. This plugin inherits that: it asks the profile, and falls back
 * to {@code src/main/java} only when the profile resolved nothing at all.
 */
final class JaxrsSourceFiles {

    private JaxrsSourceFiles() {
    }

    static List<Path> resolve(Path projectRoot, ExtractionContext context) {
        Path root = projectRoot.toAbsolutePath().normalize();
        List<Path> files = new ArrayList<>();
        for (Path sourceRoot : sourceRoots(root, context.projectProfile())) {
            files.addAll(javaFiles(sourceRoot, root, context));
        }
        return files.stream().sorted().toList();
    }

    private static List<Path> sourceRoots(Path root, ProjectProfile profile) {
        List<ProjectProfileRootResolver.ResolvedRoot> configured = ProjectProfileRootResolver.resolve(
                profile, ProjectProfileRootKinds.JAVA_SOURCE, ProjectProfileRootKinds.JAVA_TEST,
                ProjectProfileRootKinds.GENERATED_SOURCE);
        List<Path> roots = new ArrayList<>();
        if (configured.isEmpty()) {
            Path fallback = root.resolve("src/main/java").normalize();
            if (Files.exists(fallback)) {
                roots.add(fallback);
            }
            return roots;
        }
        for (ProjectProfileRootResolver.ResolvedRoot resolved : configured) {
            Path sourceRoot = root.resolve(resolved.path()).normalize();
            // Containment (feature 260): a resolved root must stay under the project root.
            if (sourceRoot.startsWith(root) && Files.exists(sourceRoot)) {
                roots.add(sourceRoot);
            }
        }
        return roots;
    }

    private static List<Path> javaFiles(Path sourceRoot, Path projectRoot, ExtractionContext context) {
        if (!Files.exists(sourceRoot)) {
            return List.of();
        }
        try (var stream = Files.walk(sourceRoot)) {
            return stream.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.toString().contains("/target/"))
                    .filter(p -> context.accepts(relativize(projectRoot, p)))
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    static String relativize(Path projectRoot, Path file) {
        Path absoluteRoot = projectRoot.toAbsolutePath().normalize();
        Path absolutePath = file.toAbsolutePath().normalize();
        if (absolutePath.startsWith(absoluteRoot)) {
            return absoluteRoot.relativize(absolutePath).toString().replace('\\', '/');
        }
        return file.toString().replace('\\', '/');
    }
}
