package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;
import io.effective.retrieval.core.api.model.ProjectProfileRootKind;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

public class ComponentLayoutRootDetector {
    public static final String ORIGIN = "component-inferred";
    private static final List<String> CONTAINERS = List.of("framework", "applications", "themes", "plugins");

    public ProjectRootInventory detect(Path projectRoot) {
        Path root = projectRoot.toAbsolutePath().normalize();
        List<String> components = new ArrayList<>();
        List<ProjectProfileRootResolver.ResolvedRoot> roots = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        for (String container : CONTAINERS) {
            Path containerRoot = root.resolve(container);
            if (!Files.isDirectory(containerRoot)) {
                continue;
            }
            if (!staysUnderRoot(root, containerRoot)) {
                diagnostics.add(containerSkip(container, "symlink_escapes_project_root"));
                continue;
            }
            try (var stream = Files.list(containerRoot)) {
                for (Path componentRoot : stream.sorted(Comparator.comparing(Path::toString)).toList()) {
                    if (!Files.isDirectory(componentRoot)) {
                        continue;
                    }
                    String component = componentRoot.getFileName().toString();
                    String componentPath = container + "/" + component;
                    String skipReason = skipReason(componentRoot, component);
                    if (skipReason != null) {
                        diagnostics.add(skip(container, component, componentPath, skipReason));
                        continue;
                    }
                    if (!staysUnderRoot(root, componentRoot)) {
                        diagnostics.add(skip(container, component, componentPath, "symlink_escapes_project_root"));
                        continue;
                    }
                    components.add(componentPath);
                    // Feature 349 (FR-010): all four kinds, each iff its directory exists, with the
                    // child paths taken from the ONE shared definition rather than repeated here.
                    for (ProjectProfileRootKind kind : ConventionalSourceLayout.kindOrder()) {
                        addRoot(root, componentRoot, componentPath, kind, kind.name(),
                                ConventionalSourceLayout.directoriesByKind().get(kind), roots,
                                diagnostics, container, component);
                    }
                }
            } catch (IOException ex) {
                diagnostics.add(skip(container, container, container, "container_read_failed"));
            }
        }
        return new ProjectRootInventory(components, roots, diagnostics);
    }

    private void addRoot(
            Path projectRoot,
            Path componentRoot,
            String componentPath,
            ProjectProfileRootKind kind,
            String configuredKey,
            String childPath,
            List<ProjectProfileRootResolver.ResolvedRoot> roots,
            List<Diagnostic> diagnostics,
            String container,
            String component
    ) {
        Path sourceRoot = componentRoot.resolve(childPath).normalize();
        if (!Files.isDirectory(sourceRoot)) {
            return;
        }
        String relative = MavenProjectRootDetector.slash(projectRoot.relativize(sourceRoot).toString());
        if (!staysUnderRoot(projectRoot, sourceRoot)) {
            diagnostics.add(skip(container, component, relative, "symlink_escapes_project_root"));
            return;
        }
        if (skipReason(sourceRoot, sourceRoot.getFileName().toString()) != null) {
            diagnostics.add(skip(container, component, relative, "generated_or_build_output"));
            return;
        }
        roots.add(new ProjectProfileRootResolver.ResolvedRoot(kind, configuredKey, relative,
                ORIGIN, componentPath, true, null));
    }

    private String skipReason(Path path, String name) {
        if (".effective-retrieval".equals(name)) {
            return "workspace_metadata";
        }
        if (name.startsWith(".")) {
            return "hidden_component";
        }
        for (Path part : path) {
            String value = part.toString();
            if ("build".equals(value) || value.startsWith("generated")) {
                return "generated_or_build_output";
            }
        }
        return null;
    }

    private boolean staysUnderRoot(Path projectRoot, Path candidate) {
        try {
            return candidate.toRealPath().startsWith(projectRoot.toRealPath());
        } catch (IOException ex) {
            return false;
        }
    }

    private Diagnostic skip(String container, String component, String root, String reason) {
        return MavenProjectRootDetector.diagnostic(ProfileDiagnosticCodes.SOURCE_ROOT_SKIPPED,
                DiagnosticSeverity.WARN, "Component-layout source root candidate was skipped.",
                Map.of("container", container, "component", component, "modulePath", container + "/" + component,
                        "root", MavenProjectRootDetector.slash(root), "reason", reason));
    }

    private Diagnostic containerSkip(String container, String reason) {
        return MavenProjectRootDetector.diagnostic(ProfileDiagnosticCodes.SOURCE_ROOT_SKIPPED,
                DiagnosticSeverity.WARN, "Component-layout container was skipped.",
                Map.of("container", container, "root", container, "reason", reason));
    }
}
