package io.effective.retrieval.core.runtime.profile;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ManualLinkSpec;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class ProjectProfileLoader {
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(new YAMLFactory());

    /**
     * Feature 098: the full top-level profile read from {@code retrieval-profile.yml}. Each section
     * defaults to empty (today's behavior) when its key is absent. Malformed shapes are diagnosed and
     * dropped, never fatal.
     */
    public record LoadedProfile(
            Map<String, Object> pluginSettings,
            Map<String, List<String>> sourceRoots,
            List<String> includePatterns,
            List<String> excludePatterns,
            List<ManualLinkSpec> manualLinks
    ) {
        public LoadedProfile {
            pluginSettings = Map.copyOf(pluginSettings == null ? Map.of() : pluginSettings);
            Map<String, List<String>> roots = new LinkedHashMap<>();
            if (sourceRoots != null) {
                sourceRoots.forEach((kind, paths) -> roots.put(kind, List.copyOf(paths)));
            }
            sourceRoots = Map.copyOf(roots);
            includePatterns = List.copyOf(includePatterns == null ? List.of() : includePatterns);
            excludePatterns = List.copyOf(excludePatterns == null ? List.of() : excludePatterns);
            manualLinks = List.copyOf(manualLinks == null ? List.of() : manualLinks);
        }

        public static LoadedProfile empty() {
            return new LoadedProfile(Map.of(), Map.of(), List.of(), List.of(), List.of());
        }
    }

    public record IndexProfile(LoadedProfile loaded, ProjectProfile profile) {}

    /** Only a confirmed absent profile permits plugins to consider supplemental defaults. */
    public IndexProfile loadForIndex(Path root, List<Diagnostic> sink, String generation) {
        boolean absent = Files.notExists(root.resolve("retrieval-profile.yml"), java.nio.file.LinkOption.NOFOLLOW_LINKS);
        LoadedProfile loaded = absent ? LoadedProfile.empty() : loadProfile(root, sink);
        return new IndexProfile(loaded, new ProjectProfile("default", root,
                loaded.includePatterns(), loaded.excludePatterns(), loaded.pluginSettings(),
                loaded.manualLinks(), loaded.sourceRoots(), generation, absent));
    }

    /** Back-compat: the pluginSettings block only. Delegates to {@link #loadProfile} (single read). */
    public Map<String, Object> loadPluginSettings(Path projectRoot, List<Diagnostic> sink) {
        return loadProfile(projectRoot, sink).pluginSettings();
    }

    /**
     * Feature 098: reads the full profile — {@code pluginSettings} plus top-level {@code sourceRoots},
     * {@code include}, and {@code exclude}. Absent keys yield empty defaults (back-compat). Malformed
     * shapes, unknown root kinds, {@code ..} traversal, and leading-slash globs are diagnosed (WARN)
     * and the offending entry dropped; loading never throws.
     */
    public LoadedProfile loadProfile(Path projectRoot, List<Diagnostic> sink) {
        Path profileFile = projectRoot.resolve("retrieval-profile.yml");
        if (!Files.isRegularFile(profileFile)) {
            return LoadedProfile.empty();
        }
        Map<?, ?> yaml;
        try (var inputStream = Files.newInputStream(profileFile)) {
            yaml = YAML_MAPPER.readValue(inputStream, Map.class);
        } catch (AccessDeniedException ex) {
            sink.add(settingsMalformedDiagnostic(
                    "retrieval-profile.yml cannot be read; check file permissions and re-index"));
            return LoadedProfile.empty();
        } catch (IOException ex) {
            sink.add(settingsMalformedDiagnostic(
                    "retrieval-profile.yml contains invalid YAML syntax; correct the file and re-index"));
            return LoadedProfile.empty();
        }
        if (yaml == null) {
            return LoadedProfile.empty();
        }
        return new LoadedProfile(
                extractPluginSettings(yaml, sink),
                extractSourceRoots(yaml, sink),
                extractGlobList(yaml, "include", sink),
                extractGlobList(yaml, "exclude", sink),
                extractManualLinks(yaml, sink));
    }

    /**
     * Feature 101 (FR-001/FR-002/FR-N09): parse the top-level {@code manualLinks} list-of-maps into
     * raw {@link ManualLinkSpec}s. Mirrors {@link #extractGlobList} robustness — absent → empty;
     * a non-list value or a non-map entry → {@code profile.settings_malformed} WARN and the offending
     * entry dropped; loading never throws. NO semantic validation here (blank/self/type/membership are
     * the indexing emitter's concern so each becomes a named {@code manual_link.*} diagnostic). Per map,
     * {@code from}/{@code to}/{@code type}/{@code rationale} are read as strings (null → {@code ""},
     * which the record trims) and any non-string scalar is rendered via {@code String.valueOf}.
     */
    private List<ManualLinkSpec> extractManualLinks(Map<?, ?> yaml, List<Diagnostic> sink) {
        Object raw = yaml.get("manualLinks");
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> rawList)) {
            sink.add(settingsMalformedDiagnostic(
                    "manualLinks must be a YAML list of {from,to,type,rationale} mappings; found: "
                    + describeType(raw)));
            return List.of();
        }
        List<ManualLinkSpec> specs = new ArrayList<>();
        for (Object item : rawList) {
            if (!(item instanceof Map<?, ?> entry)) {
                sink.add(settingsMalformedDiagnostic(
                        "manualLinks entries must be {from,to,type,rationale} mappings; found: "
                        + describeType(item)));
                continue;
            }
            specs.add(new ManualLinkSpec(
                    stringValue(entry.get("from")),
                    stringValue(entry.get("to")),
                    stringValue(entry.get("type")),
                    stringValue(entry.get("rationale"))));
        }
        return List.copyOf(specs);
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private Map<String, Object> extractPluginSettings(Map<?, ?> yaml, List<Diagnostic> sink) {
        Object raw = yaml.get("pluginSettings");
        if (raw == null) {
            return Map.of();
        }
        if (!(raw instanceof Map<?, ?> rawMap)) {
            sink.add(settingsMalformedDiagnostic(
                    "pluginSettings must be a YAML mapping (key: value pairs); found: "
                    + raw.getClass().getSimpleName()));
            return Map.of();
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> settings = (Map<String, Object>) rawMap;
        if (settings.isEmpty()) {
            return Map.of();
        }
        String keys = String.join(", ", settings.keySet());
        sink.add(settingsLoadedDiagnostic("Loaded plugin settings from retrieval-profile.yml: " + keys));
        return Map.copyOf(settings);
    }

    private Map<String, List<String>> extractSourceRoots(Map<?, ?> yaml, List<Diagnostic> sink) {
        Object raw = yaml.get("sourceRoots");
        if (raw == null) {
            return Map.of();
        }
        if (!(raw instanceof Map<?, ?> rawMap)) {
            sink.add(settingsMalformedDiagnostic(
                    "sourceRoots must be a YAML mapping of root-kind to a list of paths; found: "
                    + describeType(raw)));
            return Map.of();
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            String kind = String.valueOf(entry.getKey());
            if (!ProjectProfileRootKinds.isKnownConfiguredKey(kind)) {
                sink.add(unknownRootKindDiagnostic(kind));
                continue;
            }
            if (!(entry.getValue() instanceof List<?> rawPaths)) {
                sink.add(settingsMalformedDiagnostic(
                        "sourceRoots." + kind + " must be a list of path strings; found: "
                        + describeType(entry.getValue())));
                continue;
            }
            List<String> safePaths = new ArrayList<>();
            for (Object item : rawPaths) {
                if (!(item instanceof String path) || path.isBlank()) {
                    continue;
                }
                if (path.contains("..")) {
                    sink.add(settingsMalformedDiagnostic(
                            "sourceRoots." + kind + " path must stay within projectRoot (no '..'): " + path));
                    continue;
                }
                safePaths.add(path.trim());
            }
            if (!safePaths.isEmpty()) {
                result.put(kind, List.copyOf(safePaths));
            }
        }
        return Map.copyOf(result);
    }

    private List<String> extractGlobList(Map<?, ?> yaml, String key, List<Diagnostic> sink) {
        Object raw = yaml.get(key);
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> rawList)) {
            sink.add(settingsMalformedDiagnostic(
                    key + " must be a YAML list of glob patterns; found: " + describeType(raw)));
            return List.of();
        }
        List<String> globs = new ArrayList<>();
        for (Object item : rawList) {
            if (!(item instanceof String glob) || glob.isBlank()) {
                sink.add(settingsMalformedDiagnostic(
                        key + " entries must be non-empty glob strings; found: " + describeType(item)));
                continue;
            }
            if (glob.contains("..")) {
                sink.add(settingsMalformedDiagnostic(
                        key + " glob must stay within projectRoot (no '..'): " + glob));
                continue;
            }
            if (glob.startsWith("/")) {
                // FR-002: globs are project-root-relative; a leading '/' never matches a relative path.
                // Diagnose it (not a silent no-match) but keep it so the operator sees why it is inert.
                sink.add(settingsMalformedDiagnostic(
                        key + " glob is matched against project-root-relative paths; a leading '/' never "
                        + "matches (remove it): " + glob));
            }
            globs.add(glob);
        }
        return List.copyOf(globs);
    }

    private static String describeType(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
    }

    private static Diagnostic settingsLoadedDiagnostic(String message) {
        return new Diagnostic("profile.settings_loaded", DiagnosticSeverity.INFO,
                message, List.of(), "retrieval-profile.yml", List.of(),
                message, "profile", "retrieval-core-runtime");
    }

    private static Diagnostic settingsMalformedDiagnostic(String recoveryHint) {
        return new Diagnostic(ProfileDiagnosticCodes.SETTINGS_MALFORMED, DiagnosticSeverity.WARN,
                "retrieval-profile.yml contains a malformed configuration value",
                List.of(), "retrieval-profile.yml", List.of(),
                recoveryHint, "profile", "retrieval-core-runtime");
    }

    private static Diagnostic unknownRootKindDiagnostic(String kind) {
        return new Diagnostic(ProfileDiagnosticCodes.UNKNOWN_ROOT_KIND, DiagnosticSeverity.WARN,
                "Unknown sourceRoots kind '" + kind + "'; entry ignored",
                List.of(), "retrieval-profile.yml", List.of(),
                "Use a recognized root kind such as java.source, resource.main, or sql.source; "
                + "this entry was ignored.", "profile", "retrieval-core-runtime");
    }

    public void validatePattern(String pattern) {
        if (pattern == null || pattern.isBlank()) {
            throw new IllegalArgumentException("pattern is required");
        }
        if (pattern.contains("..")) {
            throw new IllegalArgumentException("pattern must stay within projectRoot");
        }
    }

    /**
     * Feature 467: the closed set of code extensions the {@code secret} name clause never excludes.
     * It is a safety control, so it is not configurable; adding a type is a one-line change here plus
     * a row in {@code SecretSkipPredicateTest}.
     */
    static final Set<String> CODE_EXTENSIONS = Set.of(
            "java", "kt", "kts", "groovy", "scala",                                 // JVM source
            "js", "mjs", "cjs", "jsx", "ts", "tsx",                                 // JS/TS
            "ftl", "ftlh", "ftlx", "jsp", "jspx", "jspf", "tag", "tagx", "vm");     // templates

    /**
     * The always-on secret-skip (feature 098, FR-003b; narrowed by feature 467). It runs before the
     * user file selector, so a profile {@code include} cannot re-admit a path it excludes.
     *
     * <ul>
     *   <li>FR-000: the path is lowercased ({@link Locale#ROOT}), {@code \} becomes {@code /}, and
     *       trailing {@code /} are stripped before any clause runs;</li>
     *   <li>FR-001/FR-002: the file name (last segment) contains {@code secret} and its extension is
     *       not in {@link #CODE_EXTENSIONS}; directory names never count;</li>
     *   <li>FR-003: the path ends with {@code .key} or {@code .pem};</li>
     *   <li>FR-004: some segment starts with {@code .env}, including at the project root.</li>
     * </ul>
     */
    public boolean shouldExclude(String path) {
        String normalized = normalize(path);
        String name = normalized.substring(normalized.lastIndexOf('/') + 1);
        return (name.contains("secret") && !CODE_EXTENSIONS.contains(extension(name)))
                || normalized.endsWith(".key")
                || normalized.endsWith(".pem")
                || ("/" + normalized).contains("/.env");
    }

    /** FR-000: {@code null} to empty; {@link Locale#ROOT} lowercase; {@code \} to {@code /}; no trailing {@code /}. */
    static String normalize(String path) {
        if (path == null) {
            return "";
        }
        String normalized = path.toLowerCase(Locale.ROOT).replace('\\', '/');
        int end = normalized.length();
        while (end > 0 && normalized.charAt(end - 1) == '/') {
            end--;
        }
        return normalized.substring(0, end);
    }

    /** FR-002: the text after the name's last {@code .}; empty when there is none or it is the first character. */
    static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot + 1) : "";
    }

    public Diagnostic exclusionDiagnostic(String path) {
        return new Diagnostic("profile.excluded_required_file", DiagnosticSeverity.WARN,
                "Profile excluded required-looking file " + path, List.of(), path, List.of(),
                "Review include/exclude patterns", "profile", "core");
    }

    public String profileHash(String... parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                digest.update((part == null ? "" : part).getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            return "sha256:" + HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
