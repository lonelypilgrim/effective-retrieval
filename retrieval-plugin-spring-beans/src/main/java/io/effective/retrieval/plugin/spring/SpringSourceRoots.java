package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 150 — resolves the Java source roots for the {@code spring.endpoint} extractor, mirroring
 * {@link SpringBeanArtifactExtractor}'s root resolution (configured JAVA_SOURCE/JAVA_TEST/GENERATED_SOURCE
 * roots, else the {@code src/main/java} fallback). Project-relative, in-root only.
 */
final class SpringSourceRoots {

    private SpringSourceRoots() {
    }

    static List<Path> resolve(Path projectRoot, ProjectProfile profile) {
        Path root = projectRoot.toAbsolutePath().normalize();
        List<ProjectProfileRootResolver.ResolvedRoot> configured = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.JAVA_SOURCE,
                ProjectProfileRootKinds.JAVA_TEST,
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
            if (sourceRoot.startsWith(root) && Files.exists(sourceRoot)) {
                roots.add(sourceRoot);
            }
        }
        return roots;
    }
}
