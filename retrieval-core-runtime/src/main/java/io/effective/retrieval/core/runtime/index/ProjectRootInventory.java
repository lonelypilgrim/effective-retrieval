package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

record ProjectRootInventory(
        List<String> modulePaths,
        List<ProjectProfileRootResolver.ResolvedRoot> roots,
        List<Diagnostic> diagnostics
) {
    ProjectRootInventory {
        modulePaths = sortedDistinct(modulePaths == null ? List.of() : modulePaths);
        roots = sortedRoots(roots == null ? List.of() : roots);
        diagnostics = sortedDiagnostics(diagnostics == null ? List.of() : diagnostics);
    }

    static ProjectRootInventory of(
            List<String> modulePaths,
            List<ProjectProfileRootResolver.ResolvedRoot> roots,
            List<Diagnostic> diagnostics
    ) {
        return new ProjectRootInventory(modulePaths, roots, diagnostics);
    }

    static ProjectRootInventory merge(java.nio.file.Path projectRoot, List<ProjectRootInventory> inventories) {
        if (projectRoot == null) {
            return merge(inventories);
        }
        if (inventories == null || inventories.isEmpty()) {
            return new ProjectRootInventory(List.of(), List.of(), List.of());
        }
        java.nio.file.Path canonicalProjectRoot;
        try {
            canonicalProjectRoot = projectRoot.toAbsolutePath().normalize().toRealPath();
        } catch (IOException ex) {
            canonicalProjectRoot = projectRoot.toAbsolutePath().normalize();
        }
        Set<String> modules = new LinkedHashSet<>();
        Map<String, ProjectProfileRootResolver.ResolvedRoot> rootsByPath = new LinkedHashMap<>();
        Map<java.nio.file.Path, ProjectProfileRootResolver.ResolvedRoot> rootsByCanonicalPath = new LinkedHashMap<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        for (ProjectRootInventory inventory : inventories) {
            if (inventory == null) {
                continue;
            }
            modules.addAll(inventory.modulePaths());
            for (ProjectProfileRootResolver.ResolvedRoot root : inventory.roots()) {
                java.nio.file.Path candidate = projectRoot.resolve(root.path()).normalize();
                java.nio.file.Path canonicalCandidate;
                try {
                    canonicalCandidate = candidate.toRealPath();
                } catch (IOException ex) {
                    diagnostics.add(skip(root, "unreadable_root", null));
                    continue;
                }
                if (!canonicalCandidate.startsWith(canonicalProjectRoot)) {
                    diagnostics.add(skip(root, "symlink_escapes_project_root", null));
                    continue;
                }
                ProjectProfileRootResolver.ResolvedRoot existing = rootsByCanonicalPath.get(canonicalCandidate);
                if (existing != null && existing.path().equals(root.path())) {
                    // Feature 349 (FR-011): the SAME path claimed by two detectors is PRECEDENCE,
                    // not an aliasing conflict, and the higher-ranked origin already won. Since all
                    // four detectors now run, this is the ordinary case for every root on a Maven
                    // corpus — diagnosing it would put a WARN on each one. The diagnostic below
                    // exists for a genuine ALIAS: two DIFFERENT relative paths reaching one physical
                    // directory through a symlink, which is what feature 099's tests pin.
                    continue;
                }
                if (existing != null) {
                    if (isCanonicalRelativePath(canonicalProjectRoot, canonicalCandidate, root.path())
                            && !isCanonicalRelativePath(canonicalProjectRoot, canonicalCandidate, existing.path())) {
                        rootsByCanonicalPath.put(canonicalCandidate, root);
                        rootsByPath.remove(existing.path());
                        rootsByPath.putIfAbsent(root.path(), root);
                        diagnostics.add(skip(existing, "duplicate_physical_root", root.path()));
                    } else {
                        diagnostics.add(skip(root, "duplicate_physical_root", existing.path()));
                    }
                    continue;
                }
                rootsByCanonicalPath.put(canonicalCandidate, root);
                rootsByPath.putIfAbsent(root.path(), root);
            }
            diagnostics.addAll(inventory.diagnostics());
        }
        List<ProjectProfileRootResolver.ResolvedRoot> deduped = rootsByPath.values().stream()
                .sorted(Comparator.comparing(ProjectProfileRootResolver.ResolvedRoot::path))
                .toList();
        List<ProjectProfileRootResolver.ResolvedRoot> roots =
                withoutNestedRoots(deduped, diagnostics);
        return new ProjectRootInventory(List.copyOf(modules), roots, diagnostics);
    }

    /**
     * Feature 349 (FR-014) — refuses a conventional source root that lies STRICTLY under another
     * one. Measured need: 6 such directories on camel, 3 each on cxf, nifi and karaf — archetype
     * resources and test fixtures that would otherwise be indexed as product code.
     *
     * <p><b>Order-independent because this method sorts its own input, not because its caller does.</b>
     * The refusal is a property of the candidate SET, and an ancestor always sorts before its
     * descendants (nesting implies a strict path prefix), so one forward pass over a sorted copy
     * suffices.
     *
     * <p>An earlier version relied on the caller's sort and claimed the property was "asserted by
     * feeding the same set in both orders". That claim was **false**: {@code merge} sorts, and the
     * {@code ProjectRootInventory} constructor sorts again, so both arms of that test did identical
     * work and the descendant-first arm could not fail. The final review caught it. The sort now
     * lives here, and {@link #refuseNestedRoots} is package-private so a test can hand it genuinely
     * unsorted input.
     *
     * <p><b>Only a NAMED detector's nested candidate is diagnosed</b> (FR-026b). The complement's
     * walk prunes at the ancestor, so it never enumerates a nested candidate and there is nothing to
     * report; a settings {@code include} or a pom {@code <module>} reaches one BY NAME, so that one
     * is enumerated and must say why it was dropped. Emitting a diagnostic for a candidate
     * production never produces would describe behaviour that does not happen.
     */
    private static List<ProjectProfileRootResolver.ResolvedRoot> withoutNestedRoots(
            List<ProjectProfileRootResolver.ResolvedRoot> candidates,
            List<Diagnostic> diagnostics
    ) {
        return refuseNestedRoots(candidates, diagnostics);
    }

    /** The nesting pass, sorting its own input so the result cannot depend on how it arrived. */
    static List<ProjectProfileRootResolver.ResolvedRoot> refuseNestedRoots(
            List<ProjectProfileRootResolver.ResolvedRoot> candidates,
            List<Diagnostic> diagnostics
    ) {
        List<ProjectProfileRootResolver.ResolvedRoot> sorted = candidates.stream()
                .sorted(Comparator.comparing(ProjectProfileRootResolver.ResolvedRoot::path))
                .toList();
        List<ProjectProfileRootResolver.ResolvedRoot> kept = new ArrayList<>();
        for (ProjectProfileRootResolver.ResolvedRoot root : sorted) {
            boolean nested = kept.stream().anyMatch(existing ->
                    ConventionalSourceLayout.isNestedUnder(root.path(), existing.path()));
            if (!nested) {
                kept.add(root);
                continue;
            }
            if (!FilesystemComplementRootDetector.ORIGIN.equals(root.origin())) {
                diagnostics.add(skip(root, ConventionalSourceLayout.NESTED_UNDER_SOURCE_ROOT, null));
            }
        }
        return List.copyOf(kept);
    }

    static ProjectRootInventory merge(List<ProjectRootInventory> inventories) {
        if (inventories == null || inventories.isEmpty()) {
            return new ProjectRootInventory(List.of(), List.of(), List.of());
        }
        Set<String> modules = new LinkedHashSet<>();
        Map<String, ProjectProfileRootResolver.ResolvedRoot> rootsByPath = new LinkedHashMap<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        for (ProjectRootInventory inventory : inventories) {
            if (inventory == null) {
                continue;
            }
            modules.addAll(inventory.modulePaths());
            for (ProjectProfileRootResolver.ResolvedRoot root : inventory.roots()) {
                rootsByPath.putIfAbsent(root.path(), root);
            }
            diagnostics.addAll(inventory.diagnostics());
        }
        List<ProjectProfileRootResolver.ResolvedRoot> roots = rootsByPath.values().stream()
                .sorted(Comparator.comparing(ProjectProfileRootResolver.ResolvedRoot::path))
                .toList();
        return new ProjectRootInventory(List.copyOf(modules), roots, diagnostics);
    }

    private static List<String> sortedDistinct(List<String> values) {
        return values.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .distinct()
                .sorted()
                .toList();
    }

    private static List<ProjectProfileRootResolver.ResolvedRoot> sortedRoots(
            List<ProjectProfileRootResolver.ResolvedRoot> roots
    ) {
        return roots.stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(ProjectProfileRootResolver.ResolvedRoot::path))
                .toList();
    }

    private static List<Diagnostic> sortedDiagnostics(List<Diagnostic> diagnostics) {
        return diagnostics.stream()
                .filter(Objects::nonNull)
                .sorted(Comparator
                        .comparing((Diagnostic diagnostic) -> detail(diagnostic, "root"))
                        .thenComparing(diagnostic -> detail(diagnostic, "modulePath"))
                        .thenComparing(Diagnostic::code)
                        .thenComparing(Diagnostic::message))
                .toList();
    }

    private static String detail(Diagnostic diagnostic, String key) {
        Object value = diagnostic.details().get(key);
        return value == null ? "" : value.toString();
    }

    private static boolean isCanonicalRelativePath(
            java.nio.file.Path canonicalProjectRoot,
            java.nio.file.Path canonicalCandidate,
            String rootPath
    ) {
        if (!canonicalCandidate.startsWith(canonicalProjectRoot)) {
            return false;
        }
        String canonicalRelative = MavenProjectRootDetector.slash(canonicalProjectRoot.relativize(canonicalCandidate)
                .toString());
        return canonicalRelative.equals(rootPath);
    }

    private static Diagnostic skip(
            ProjectProfileRootResolver.ResolvedRoot root,
            String reason,
            String duplicateOf
    ) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("root", root.path());
        if (root.modulePath() != null) {
            details.put("modulePath", root.modulePath());
        }
        details.put("origin", root.origin());
        details.put("reason", reason);
        if (duplicateOf != null) {
            details.put("duplicateOf", duplicateOf);
        }
        return MavenProjectRootDetector.diagnostic(ProfileDiagnosticCodes.SOURCE_ROOT_SKIPPED,
                DiagnosticSeverity.WARN, "Inferred source root candidate was skipped.",
                Map.copyOf(details));
    }
}
