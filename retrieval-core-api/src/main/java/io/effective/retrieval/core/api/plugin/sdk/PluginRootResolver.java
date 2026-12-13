package io.effective.retrieval.core.api.plugin.sdk;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKind;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Resolves a plugin's source roots from {@code pluginSettings.<pluginId>.roots},
 * falling back to caller-supplied defaults. Reads from
 * {@link ProjectProfile#pluginSettings()} — distinct from
 * {@code io.effective.retrieval.core.api.model.ProjectProfileRootResolver}
 * which reads from {@link ProjectProfile#sourceRoots()}.
 *
 * <p>Plugin authors writing a new plugin (e.g., 042 FreeMarker, 043 Spring
 * Security, 044 Struts XML) call {@link #resolve(ProjectProfile, String, Path, List, Consumer)}
 * to obtain the list of absolute directory paths to walk. The resolver
 * emits exactly one {@code <pluginId>.malformed_settings} or
 * {@code <pluginId>.no_roots_match} diagnostic per call when applicable.
 *
 * @since 041
 */
public final class PluginRootResolver {

    private static final String GENERATION_ID = "artifacts-1";
    private static final String SOURCE_LOCATION = "retrieval-profile.yml";

    public static final String ORIGIN_PLUGIN_SETTINGS = "plugin-settings";

    private PluginRootResolver() {}

    public static List<Path> resolve(
            ProjectProfile profile,
            String pluginId,
            Path projectRoot,
            List<String> defaults,
            Consumer<Diagnostic> diagnosticSink) {
        return resolveScope(profile, pluginId, projectRoot, defaults, diagnosticSink).includedPaths();
    }

    public static List<Path> resolve(
            ProjectProfile profile,
            String pluginId,
            Path projectRoot,
            List<String> defaults,
            Consumer<Diagnostic> diagnosticSink,
            ProjectProfileRootKind... sourceRootKinds) {
        return resolveScope(profile, pluginId, projectRoot, defaults, diagnosticSink, sourceRootKinds).includedPaths();
    }

    /**
     * Feature 099: resolves a plugin's file roots through one metadata-bearing path:
     * valid plugin roots override, malformed plugin roots fall back to sourceRoots/defaults,
     * valid-but-missing plugin roots produce no included paths, sourceRoots are next, and
     * caller defaults are last.
     */
    public static ResolvedScope resolveScope(
            ProjectProfile profile,
            String pluginId,
            Path projectRoot,
            List<String> defaults,
            Consumer<Diagnostic> diagnosticSink,
            ProjectProfileRootKind... sourceRootKinds) {
        if (pluginId == null || pluginId.isBlank()) {
            throw new IllegalArgumentException("pluginId is required");
        }
        if (projectRoot == null) {
            throw new IllegalArgumentException("projectRoot is required");
        }
        Path base = projectRoot.toAbsolutePath().normalize();
        List<String> safeDefaults = defaults == null ? List.of() : defaults;
        Map<String, Object> pluginSettings = profile == null ? null : profile.pluginSettings();
        PluginRootConfig pluginRoots = pluginRootConfig(pluginSettings, pluginId, diagnosticSink);
        if (pluginRoots.validOverride()) {
            List<ResolvedRoot> roots = resolveConfiguredRoots(
                    base, pluginId, pluginRoots.roots(), ORIGIN_PLUGIN_SETTINGS,
                    "pluginSettings." + pluginId + ".roots", null, diagnosticSink);
            if (includedPaths(roots).isEmpty() && roots.stream().allMatch(ResolvedRoot::missing)) {
                emit(diagnosticSink, pluginId,
                        "no_roots_match",
                        "pluginSettings." + pluginId + ".roots resolved to zero existing directories",
                        "Add a roots entry to pluginSettings." + pluginId + ".roots pointing at an existing directory under the project root.",
                        Map.of("key", "pluginSettings." + pluginId + ".roots",
                                "configuredRoots", pluginRoots.roots()));
            }
            return new ResolvedScope(pluginId, base, roots);
        }

        List<ResolvedRoot> sourceRoots = resolveSourceRoots(base, profile, pluginId, diagnosticSink, sourceRootKinds);
        if (!sourceRoots.isEmpty()) {
            if (includedPaths(sourceRoots).isEmpty() && sourceRoots.stream().allMatch(ResolvedRoot::missing)) {
                emit(diagnosticSink, pluginId,
                        "no_roots_match",
                        "sourceRoots for plugin " + pluginId + " resolved to zero existing directories",
                        "Create the configured sourceRoots directories or remove the stale entries from retrieval-profile.yml.",
                        Map.of("key", "sourceRoots"));
            }
            // Feature 099 review follow-up: configured sourceRoots REPLACE (not extend) the plugin's
            // built-in default roots. Make that displacement observable so a partially configured
            // profile cannot silently shrink a plugin's scan scope.
            if (!safeDefaults.isEmpty()) {
                emit(diagnosticSink, pluginId, DiagnosticSeverity.INFO,
                        "defaults_displaced",
                        "Configured sourceRoots replaced the built-in default roots of plugin " + pluginId
                                + "; default roots are no longer scanned",
                        "If files under the plugin's default roots should still be indexed, add those directories to sourceRoots or to pluginSettings." + pluginId + ".roots.",
                        Map.of("key", "sourceRoots", "displacedDefaults", safeDefaults));
            }
            return new ResolvedScope(pluginId, base, sourceRoots);
        }

        List<ResolvedRoot> defaultRoots = resolveConfiguredRoots(
                base, pluginId, safeDefaults, "default", "defaults", null, diagnosticSink);
        return new ResolvedScope(pluginId, base, defaultRoots);
    }

    /**
     * Feature 099: builds the per-plugin include/exclude selector from
     * {@code pluginSettings.<pluginId>.include} and {@code .exclude}. Malformed selector settings are
     * non-fatal and fall back to accept-all so one plugin's bad selector does not suppress indexing.
     */
    public static FileSelector pluginFileSelector(
            ProjectProfile profile,
            String pluginId,
            Consumer<Diagnostic> diagnosticSink) {
        if (pluginId == null || pluginId.isBlank()) {
            throw new IllegalArgumentException("pluginId is required");
        }
        Map<String, Object> pluginSettings = profile == null ? null : profile.pluginSettings();
        if (pluginSettings == null) {
            return FileSelector.acceptAll();
        }
        Object pluginEntry = pluginSettings.get(pluginId);
        if (pluginEntry == null) {
            return FileSelector.acceptAll();
        }
        if (!(pluginEntry instanceof Map<?, ?> pluginMap)) {
            emit(diagnosticSink, pluginId,
                    "malformed_settings",
                    "pluginSettings." + pluginId + " must be a Map; observed type: " + simpleType(pluginEntry),
                    "Set pluginSettings." + pluginId + " to a Map of configuration keys; plugin selector ignored.",
                    Map.of("key", "pluginSettings." + pluginId,
                            "observedType", pluginEntry.getClass().getSimpleName()));
            return FileSelector.acceptAll();
        }
        List<String> includes = selectorPatterns(pluginMap, pluginId, "include", diagnosticSink);
        if (includes == null) {
            return FileSelector.acceptAll();
        }
        List<String> excludes = selectorPatterns(pluginMap, pluginId, "exclude", diagnosticSink);
        if (excludes == null) {
            return FileSelector.acceptAll();
        }
        return FileSelector.of(includes, excludes);
    }

    private static List<String> selectorPatterns(
            Map<?, ?> pluginMap,
            String pluginId,
            String key,
            Consumer<Diagnostic> diagnosticSink) {
        Object raw = pluginMap.get(key);
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            emit(diagnosticSink, pluginId,
                    "malformed_settings",
                    "pluginSettings." + pluginId + "." + key + " must be a List; observed type: "
                            + simpleType(raw),
                    "Set pluginSettings." + pluginId + "." + key
                            + " to a YAML list of project-root-relative glob patterns; plugin selector ignored.",
                    Map.of("key", "pluginSettings." + pluginId + "." + key,
                            "observedType", raw.getClass().getSimpleName()));
            return null;
        }
        List<String> patterns = new ArrayList<>();
        for (Object entry : list) {
            if (!(entry instanceof String pattern)) {
                String observedType = entry == null ? "null" : entry.getClass().getSimpleName();
                emit(diagnosticSink, pluginId,
                        "malformed_settings",
                        "pluginSettings." + pluginId + "." + key
                                + " contains a non-string pattern of type: " + observedType,
                        "Use only string glob patterns in pluginSettings." + pluginId + "." + key
                                + "; plugin selector ignored.",
                        Map.of("key", "pluginSettings." + pluginId + "." + key,
                                "observedType", observedType));
                return null;
            }
            String normalized = pattern.replace('\\', '/').trim();
            if (normalized.isBlank()) {
                emit(diagnosticSink, pluginId,
                        "malformed_settings",
                        "pluginSettings." + pluginId + "." + key
                                + " contains a blank glob pattern",
                        "Remove blank patterns from pluginSettings." + pluginId + "." + key
                                + "; plugin selector ignored.",
                        Map.of("key", "pluginSettings." + pluginId + "." + key));
                return null;
            }
            if (normalized.startsWith("/") || containsTraversal(normalized)) {
                emit(diagnosticSink, pluginId,
                        "malformed_settings",
                        "pluginSettings." + pluginId + "." + key
                                + " rejects unsafe glob pattern: " + pattern,
                        "Use project-root-relative glob patterns without leading '/' or '..' segments; plugin selector ignored.",
                        Map.of("key", "pluginSettings." + pluginId + "." + key,
                                "rejectedEntry", pattern));
                return null;
            }
            patterns.add(normalized);
        }
        return List.copyOf(patterns);
    }

    private static PluginRootConfig pluginRootConfig(
            Map<String, Object> pluginSettings,
            String pluginId,
            Consumer<Diagnostic> diagnosticSink) {
        if (pluginSettings == null) {
            return PluginRootConfig.absent();
        }
        Object pluginEntry = pluginSettings.get(pluginId);
        if (pluginEntry == null) {
            return PluginRootConfig.absent();
        }
        if (!(pluginEntry instanceof Map<?, ?> pluginMap)) {
            emit(diagnosticSink, pluginId,
                    "malformed_settings",
                    "pluginSettings." + pluginId + " must be a Map; observed type: " + simpleType(pluginEntry),
                    "Set pluginSettings." + pluginId + " to a Map of configuration keys; falling back to sourceRoots/defaults.",
                    Map.of("key", "pluginSettings." + pluginId,
                            "observedType", pluginEntry.getClass().getSimpleName()));
            return PluginRootConfig.absent();
        }
        Object rootsEntry = pluginMap.get("roots");
        if (rootsEntry == null) {
            return PluginRootConfig.absent();
        }
        if (!(rootsEntry instanceof List<?> rootsList)) {
            emit(diagnosticSink, pluginId,
                    "malformed_settings",
                    "pluginSettings." + pluginId + ".roots must be a List; observed type: " + simpleType(rootsEntry),
                    "Set pluginSettings." + pluginId + ".roots to a YAML list of project-root-relative paths; falling back to sourceRoots/defaults.",
                    Map.of("key", "pluginSettings." + pluginId + ".roots",
                            "observedType", rootsEntry.getClass().getSimpleName()));
            return PluginRootConfig.absent();
        }
        if (rootsList.isEmpty()) {
            emit(diagnosticSink, pluginId,
                    "malformed_settings",
                    "pluginSettings." + pluginId + ".roots must not be empty",
                    "Remove the empty roots override or add project-root-relative paths; falling back to sourceRoots/defaults.",
                    Map.of("key", "pluginSettings." + pluginId + ".roots"));
            return PluginRootConfig.absent();
        }
        for (Object entry : rootsList) {
            if (!(entry instanceof String entryString)) {
                String observedType = entry == null ? "null" : entry.getClass().getSimpleName();
                emit(diagnosticSink, pluginId,
                        "malformed_settings",
                        "pluginSettings." + pluginId + ".roots contains a non-string entry of type: "
                                + observedType,
                        "Use only string project-root-relative paths in pluginSettings." + pluginId
                                + ".roots; falling back to sourceRoots/defaults.",
                        Map.of("key", "pluginSettings." + pluginId + ".roots",
                                "observedType", observedType));
                return PluginRootConfig.absent();
            }
            if (entryString == null || entryString.isBlank()) {
                emit(diagnosticSink, pluginId,
                        "malformed_settings",
                        "pluginSettings." + pluginId + ".roots contains a null or blank entry",
                        "Remove null/blank entries from pluginSettings." + pluginId + ".roots; falling back to sourceRoots/defaults.",
                        Map.of("key", "pluginSettings." + pluginId + ".roots"));
                return PluginRootConfig.absent();
            }
            if (Path.of(entryString).isAbsolute() || containsTraversal(entryString)) {
                emit(diagnosticSink, pluginId,
                        "malformed_settings",
                        "pluginSettings." + pluginId + ".roots rejects unsafe path: " + entryString
                                + " (absolute paths and `..` traversals are rejected)",
                        "Use project-root-relative paths without `..` segments in pluginSettings." + pluginId + ".roots; falling back to sourceRoots/defaults.",
                        Map.of("key", "pluginSettings." + pluginId + ".roots",
                                "rejectedEntry", entryString));
                return PluginRootConfig.absent();
            }
        }
        List<String> stringRoots = new ArrayList<>(rootsList.size());
        for (Object entry : rootsList) {
            stringRoots.add((String) entry);
        }
        return PluginRootConfig.valid(stringRoots);
    }

    private static List<ResolvedRoot> resolveSourceRoots(
            Path projectRoot,
            ProjectProfile profile,
            String pluginId,
            Consumer<Diagnostic> diagnosticSink,
            ProjectProfileRootKind... sourceRootKinds) {
        if (sourceRootKinds == null || sourceRootKinds.length == 0) {
            return List.of();
        }
        List<ProjectProfileRootResolver.ResolvedRoot> configured =
                ProjectProfileRootResolver.resolve(profile, sourceRootKinds);
        if (configured.isEmpty()) {
            return List.of();
        }
        List<ResolvedRoot> roots = new ArrayList<>();
        LinkedHashSet<Path> seen = new LinkedHashSet<>();
        for (ProjectProfileRootResolver.ResolvedRoot root : configured) {
            roots.add(resolveOneRoot(projectRoot, pluginId, root.path(), "sourceRoots",
                    root.configuredKey(), root.kind().name(), diagnosticSink, seen));
        }
        return List.copyOf(roots);
    }

    private static List<ResolvedRoot> resolveConfiguredRoots(
            Path projectRoot,
            String pluginId,
            List<String> relativePaths,
            String origin,
            String configuredKey,
            String rootKind,
            Consumer<Diagnostic> diagnosticSink) {
        LinkedHashSet<Path> seen = new LinkedHashSet<>();
        List<ResolvedRoot> resolved = new ArrayList<>();
        for (String relative : relativePaths) {
            if (relative == null || relative.isBlank()) {
                continue;
            }
            resolved.add(resolveOneRoot(projectRoot, pluginId, relative, origin, configuredKey, rootKind,
                    diagnosticSink, seen));
        }
        return List.copyOf(resolved);
    }

    private static ResolvedRoot resolveOneRoot(
            Path projectRoot,
            String pluginId,
            String relative,
            String origin,
            String configuredKey,
            String rootKind,
            Consumer<Diagnostic> diagnosticSink,
            LinkedHashSet<Path> seen) {
        String normalizedRelative = normalizeRelative(relative);
        Path candidate = projectRoot.resolve(normalizedRelative).toAbsolutePath().normalize();
        if (!Files.isDirectory(candidate)) {
            return new ResolvedRoot(candidate, normalizedRelative, origin, configuredKey, rootKind, false, "missing");
        }
        Path realProjectRoot = realPath(projectRoot);
        Path realCandidate;
        try {
            realCandidate = candidate.toRealPath();
        } catch (IOException ex) {
            emitUnsafePath(diagnosticSink, pluginId, configuredKey, normalizedRelative,
                    "Root cannot be resolved safely: " + normalizedRelative);
            return new ResolvedRoot(candidate, normalizedRelative, origin, configuredKey, rootKind, false,
                    "unsafe_path");
        }
        if (!realCandidate.startsWith(realProjectRoot)) {
            emitUnsafePath(diagnosticSink, pluginId, configuredKey, normalizedRelative,
                    "Root escapes project root: " + normalizedRelative);
            return new ResolvedRoot(candidate, normalizedRelative, origin, configuredKey, rootKind, false,
                    "unsafe_path");
        }
        Path includedPath = candidate.toAbsolutePath().normalize();
        if (!seen.add(includedPath)) {
            return new ResolvedRoot(includedPath, normalizedRelative, origin, configuredKey, rootKind, false,
                    "duplicate");
        }
        return new ResolvedRoot(includedPath, normalizedRelative, origin, configuredKey, rootKind, true, null);
    }

    private static List<Path> includedPaths(List<ResolvedRoot> roots) {
        return roots.stream().filter(ResolvedRoot::included).map(ResolvedRoot::path).toList();
    }

    private static String normalizeRelative(String relative) {
        String normalized = relative.replace('\\', '/').trim();
        return normalized.isEmpty() ? "." : normalized;
    }

    private static Path realPath(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException ex) {
            return path.toAbsolutePath().normalize();
        }
    }

    private static void emitUnsafePath(
            Consumer<Diagnostic> diagnosticSink,
            String pluginId,
            String key,
            String rejectedEntry,
            String message) {
        emit(diagnosticSink, pluginId,
                "unsafe_path",
                message,
                "Use a project-root-contained directory and avoid symlink escapes.",
                Map.of("key", key == null ? "roots" : key,
                        "rejectedEntry", rejectedEntry));
    }

    private static boolean containsTraversal(String path) {
        String normalized = path.replace('\\', '/');
        for (String segment : normalized.split("/")) {
            if (segment.equals("..")) {
                return true;
            }
        }
        return false;
    }

    private static String simpleType(Object raw) {
        if (raw instanceof List<?>) {
            return "List";
        }
        if (raw instanceof Map<?, ?>) {
            return "Map";
        }
        return raw.getClass().getSimpleName();
    }

    private static void emit(
            Consumer<Diagnostic> sink,
            String pluginId,
            String codeSuffix,
            String message,
            String recommendedAction,
            Map<String, Object> details) {
        emit(sink, pluginId, DiagnosticSeverity.WARN, codeSuffix, message, recommendedAction, details);
    }

    private static void emit(
            Consumer<Diagnostic> sink,
            String pluginId,
            DiagnosticSeverity severity,
            String codeSuffix,
            String message,
            String recommendedAction,
            Map<String, Object> details) {
        if (sink == null) {
            return;
        }
        sink.accept(new Diagnostic(
                pluginId + "." + codeSuffix,
                severity,
                message,
                List.of(),
                SOURCE_LOCATION,
                List.of(),
                recommendedAction,
                GENERATION_ID,
                pluginId,
                new LinkedHashMap<>(details)));
    }

    private record PluginRootConfig(boolean validOverride, List<String> roots) {
        private PluginRootConfig {
            roots = List.copyOf(roots == null ? List.of() : roots);
        }

        private static PluginRootConfig absent() {
            return new PluginRootConfig(false, List.of());
        }

        private static PluginRootConfig valid(List<String> roots) {
            return new PluginRootConfig(true, roots);
        }
    }

    public record ResolvedScope(String pluginId, Path projectRoot, List<ResolvedRoot> roots) {
        public ResolvedScope {
            if (pluginId == null || pluginId.isBlank()) {
                throw new IllegalArgumentException("pluginId is required");
            }
            projectRoot = Objects.requireNonNull(projectRoot, "projectRoot").toAbsolutePath().normalize();
            roots = List.copyOf(roots == null ? List.of() : roots);
        }

        public List<Path> includedPaths() {
            return roots.stream().filter(ResolvedRoot::included).map(ResolvedRoot::path).toList();
        }

        /**
         * Feature 466 (FR-004): true exactly when {@code resolveScope} took the valid
         * {@code pluginSettings.<id>.roots} arm, even when every configured root is missing. A
         * malformed override falls back to the sourceRoots or defaults arm, so this is false there.
         */
        public boolean fromPluginSettings() {
            return !roots.isEmpty() && roots.stream().allMatch(r -> ORIGIN_PLUGIN_SETTINGS.equals(r.origin()));
        }
    }

    public record ResolvedRoot(
            Path path,
            String relativePath,
            String origin,
            String configuredKey,
            String rootKind,
            boolean included,
            String skipReason) {
        public ResolvedRoot {
            path = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
            if (relativePath == null || relativePath.isBlank()) {
                throw new IllegalArgumentException("relativePath is required");
            }
            relativePath = normalizeRelative(relativePath);
            if (origin == null || origin.isBlank()) {
                throw new IllegalArgumentException("origin is required");
            }
            origin = origin.trim();
            configuredKey = configuredKey == null || configuredKey.isBlank() ? null : configuredKey.trim();
            rootKind = rootKind == null || rootKind.isBlank() ? null : rootKind.trim();
            skipReason = skipReason == null || skipReason.isBlank() ? null : skipReason.trim();
            if (included && skipReason != null) {
                throw new IllegalArgumentException("skipReason requires excluded root");
            }
        }

        public boolean missing() {
            return "missing".equals(skipReason);
        }
    }
}
