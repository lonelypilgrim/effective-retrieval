package io.effective.retrieval.core.api.model;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class ProjectProfileRootResolver {
    private ProjectProfileRootResolver() {
    }

    public static List<ResolvedRoot> resolve(ProjectProfile profile, ProjectProfileRootKind... requestedKinds) {
        if (profile == null || requestedKinds == null || requestedKinds.length == 0) {
            return List.of();
        }
        Map<String, List<String>> configured = profile.sourceRoots() == null ? Map.of() : profile.sourceRoots();
        List<ResolvedRoot> roots = new ArrayList<>();
        Set<String> seenPaths = new LinkedHashSet<>();
        for (ProjectProfileRootKind kind : requestedKinds) {
            ProjectProfileRootKind requestedKind = Objects.requireNonNull(kind, "requested root kind");
            for (String configuredKey : ProjectProfileRootKinds.configuredKeys(requestedKind)) {
                for (String configuredPath : configured.getOrDefault(configuredKey, List.of())) {
                    if (configuredPath == null || configuredPath.isBlank()) {
                        continue;
                    }
                    String path = configuredPath.trim();
                    if (seenPaths.add(path)) {
                        roots.add(new ResolvedRoot(requestedKind, configuredKey, path));
                    }
                }
            }
        }
        return List.copyOf(roots);
    }

    public record ResolvedRoot(
            ProjectProfileRootKind kind,
            String configuredKey,
            String path,
            String origin,
            String modulePath,
            boolean included,
            String skipReason
    ) {
        public ResolvedRoot(ProjectProfileRootKind kind, String configuredKey, String path) {
            this(kind, configuredKey, path, "explicit", null, true, null);
        }

        public ResolvedRoot {
            kind = Objects.requireNonNull(kind, "kind");
            configuredKey = Objects.requireNonNull(configuredKey, "configuredKey");
            if (path == null || path.isBlank()) {
                throw new IllegalArgumentException("path is required");
            }
            path = path.trim();
            if (origin == null || origin.isBlank()) {
                throw new IllegalArgumentException("origin is required");
            }
            origin = origin.trim();
            modulePath = blankToNull(modulePath);
            skipReason = blankToNull(skipReason);
            if (included && skipReason != null) {
                throw new IllegalArgumentException("skipReason requires excluded root");
            }
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
