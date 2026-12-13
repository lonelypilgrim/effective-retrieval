package io.effective.retrieval.javaparse.constant;

import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;

/**
 * The project's Java inputs for constant binding: every {@code .java} file under the profile's JAVA_SOURCE,
 * JAVA_TEST and GENERATED_SOURCE roots ({@code src/main/java} when the profile names none), sorted, inside
 * the project root. Callers apply their own admission predicate.
 */
public final class JavaSourceRoots {
    private JavaSourceRoots() {}

    public static List<Path> candidates(Path root, ProjectProfile profile) throws IOException {
        var configured = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.JAVA_SOURCE, ProjectProfileRootKinds.JAVA_TEST,
                ProjectProfileRootKinds.GENERATED_SOURCE);
        List<String> roots = configured.isEmpty() ? List.of("src/main/java") : configured.stream()
                .filter(ProjectProfileRootResolver.ResolvedRoot::included)
                .map(ProjectProfileRootResolver.ResolvedRoot::path).toList();
        Path realRoot = root.toRealPath();
        var paths = new TreeSet<Path>();
        for (String source : roots) {
            Path candidate = root.resolve(source).normalize();
            if (!candidate.startsWith(root) || !Files.isDirectory(candidate) || !candidate.toRealPath().startsWith(realRoot)) {
                continue;
            }
            try (var walk = Files.walk(candidate)) {
                walk.filter(file -> file.getFileName().toString().endsWith(".java"))
                        .filter(Files::isRegularFile).forEach(paths::add);
            }
        }
        return List.copyOf(paths);
    }
}
