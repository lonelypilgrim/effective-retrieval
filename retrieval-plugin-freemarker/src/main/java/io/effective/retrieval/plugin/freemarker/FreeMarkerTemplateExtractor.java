package io.effective.retrieval.plugin.freemarker;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.plugin.sdk.FilePatternSelector;
import io.effective.retrieval.core.api.plugin.sdk.PluginNameWalk;
import io.effective.retrieval.core.api.plugin.sdk.PluginRootResolver;
import io.effective.retrieval.core.api.plugin.sdk.PluginSettingsReader;
import io.effective.retrieval.core.api.plugin.sdk.RegexExtractorTemplate;
import io.effective.retrieval.core.api.plugin.sdk.RegexExtractorTemplate.NamedPattern;
import io.effective.retrieval.core.api.plugin.sdk.RegexExtractorTemplate.RegexMatch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

final class FreeMarkerTemplateExtractor {

    static final long MAX_FILE_SIZE_BYTES = 10L * 1024L * 1024L;

    private static final List<String> DEFAULT_ROOTS = List.of("webapp/WEB-INF/templates");
    private static final List<String> DEFAULT_EXTENSIONS = List.of(".ftl");
    // Feature 100: default filePatterns selector (*.ftl). Used when filePatterns is configured;
    // the legacy extensions mechanism remains active when only extensions (not filePatterns) is set.
    private static final FilePatternSelector DEFAULT_FILE_PATTERN_SELECTOR =
            FilePatternSelector.defaultOf(List.of("*.ftl"));

    private static final String PRODUCER = "freemarker";
    private static final String GENERATION_ID = "artifacts-1";

    // Feature 082R(b): widen action-value coverage so the Form Actions section is populated for
    // real templates. The original pattern required `action` to be the FIRST attribute and only
    // matched double quotes, so single-quoted, attribute-reordered (`<form id=.. action=..>` or
    // `method` before `action`), and many interpolated forms produced an empty section. Now `action`
    // may appear anywhere in the (single-line) <form> tag, in single OR double quotes, with the raw
    // (possibly `${...}`) target preserved verbatim. `method` is still captured when it immediately
    // follows `action` (it is omitted from the structure projection but defaulted by buildFormActions).
    // Macro/taglib forms (<@spring.form>, <s:form>) remain out of scope. No DOTALL (the tag stays on
    // one line in practice); `\b` after `<form` avoids matching `<formfield>`-style tags.
    private static final NamedPattern FORM_ACTION_PATTERN = new NamedPattern(
            "formAction",
            Pattern.compile("<form\\b[^>]*?\\baction=[\"']([^\"']+)[\"'](?:\\s+method=[\"']([^\"']+)[\"'])?",
                    Pattern.CASE_INSENSITIVE));
    private static final NamedPattern INCLUDE_PATTERN = new NamedPattern(
            "include", Pattern.compile("<#include\\s+\"([^\"]+)\""));
    // Feature 073: <#import "/lib/common.ftl" as c> — the imported template path is the dependency;
    // the `as <alias>` is optional and not captured (mirrors the include pattern's path-only shape).
    private static final NamedPattern IMPORT_PATTERN = new NamedPattern(
            "import", Pattern.compile("<#import\\s+\"([^\"]+)\""));
    private static final NamedPattern MACRO_PATTERN = new NamedPattern(
            "macro", Pattern.compile("<#macro\\s+(\\w+)"));
    private static final NamedPattern MODEL_VAR_PATTERN = new NamedPattern(
            "modelVar", Pattern.compile("\\$\\{([^}]+)\\}"));
    private static final NamedPattern SECURITY_EXPRESSION_PATTERN = new NamedPattern(
            "securityExpression",
            Pattern.compile("<@security\\.\\w+\\s+access=\"([^\"]+)\""));
    private static final NamedPattern SCRIPT_REF_PATTERN = new NamedPattern(
            "scriptRef",
            Pattern.compile("<script[^>]+src=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE));
    // Feature 078: generic HTML form field names — <input>/<select>/<textarea name="...">. Works on
    // any FTL/HTML form (no framework-taglib assumptions); the name attribute may appear anywhere in
    // the tag, so the `name` capture is anchored to the tag open only.
    private static final NamedPattern FORM_FIELD_PATTERN = new NamedPattern(
            "formField",
            Pattern.compile("<(?:input|select|textarea)\\b[^>]*?\\bname=\"([^\"]+)\"",
                    Pattern.CASE_INSENSITIVE));

    private static final List<NamedPattern> ALL_PATTERNS = List.of(
            FORM_ACTION_PATTERN, FORM_FIELD_PATTERN, INCLUDE_PATTERN, IMPORT_PATTERN, MACRO_PATTERN,
            MODEL_VAR_PATTERN, SECURITY_EXPRESSION_PATTERN, SCRIPT_REF_PATTERN);

    List<Artifact> extract(Path projectRoot, ProjectProfile profile, java.util.function.Consumer<Diagnostic> sink) {
        return extract(projectRoot, profile, sink, relativePath -> true);
    }

    // Feature 098: file-selection predicate threaded from ExtractionContext.accepts (filter before read).
    @SuppressWarnings("unchecked")
    List<Artifact> extract(Path projectRoot, ProjectProfile profile, java.util.function.Consumer<Diagnostic> sink,
            java.util.function.Predicate<String> accept) {
        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, FreeMarkerRetrievalPlugin.PLUGIN_ID, projectRoot, DEFAULT_ROOTS, sink,
                ProjectProfileRootKinds.FTL_SOURCE,
                ProjectProfileRootKinds.RESOURCE_MAIN,
                ProjectProfileRootKinds.WEB_RESOURCE);
        List<Path> roots = scope.includedPaths();
        // Feature 466 (FR-001, FR-004): templates outside the resolved roots are walked and appended
        // after the rooted ones, unless a valid pluginSettings.freemarker.roots fixes the scope exactly.
        boolean walk = !scope.fromPluginSettings();

        Map<String, Object> pluginSettings = profile == null ? Map.of() : profile.pluginSettings();
        Map<String, Object> freemarkerSettings = pluginSettings != null
                && pluginSettings.get(FreeMarkerRetrievalPlugin.PLUGIN_ID) instanceof Map<?, ?> map
                ? (Map<String, Object>) map
                : Map.of();

        // Feature 100: filePatterns takes precedence over extensions (FR-006).
        // If filePatterns is configured, it wins; extensions is treated as redundant and triggers a warning.
        FilePatternSelector filePatternSelector = resolveFilePatternSelector(freemarkerSettings, sink);

        List<Artifact> artifacts = new ArrayList<>();
        if (filePatternSelector != null) {
            // filePatterns is active — check if extensions is also set (redundant_setting)
            boolean hasExtensionsSetting = freemarkerSettings.containsKey("extensions");
            if (hasExtensionsSetting) {
                sink.accept(redundantSettingDiagnostic());
            }
            int totalMatchingFiles = 0;
            for (Path root : roots) {
                artifacts.addAll(extractFromRootWithSelector(projectRoot, root, filePatternSelector, sink, accept));
                totalMatchingFiles += countMatchingFiles(root, filePatternSelector);
            }
            if (walk) {
                PluginNameWalk.Result walked = PluginNameWalk.walk(
                        projectRoot, filePatternSelector::matches, Set.of(), roots, accept);
                artifacts.addAll(extractFiles(projectRoot, walked.acceptedFiles(), sink));
                // FR-008: walk admissions count before accept, as countMatchingFiles counts rooted files.
                totalMatchingFiles += walked.admittedCount();
            }
            // FR-020 (F-1): configured filePatterns matched zero files — operator trap diagnostic.
            // Emit ONLY when ≥1 root was scanned and configured patterns matched nothing.
            if (!roots.isEmpty() && totalMatchingFiles == 0) {
                Object fp = freemarkerSettings.get("filePatterns");
                List<String> configuredPatterns = (fp instanceof List<?> rawList)
                        ? rawList.stream().filter(e -> e instanceof String).map(e -> (String) e).toList()
                        : List.of();
                sink.accept(zeroMatchDiagnostic(configuredPatterns));
            }
        } else {
            // No filePatterns configured — fall back to extensions mechanism.
            PluginSettingsReader<List> extensionsReader = PluginSettingsReader.<List>builder(FreeMarkerRetrievalPlugin.PLUGIN_ID)
                    .key("extensions")
                    .type(List.class, raw -> (List) raw)
                    .defaultValue((List) DEFAULT_EXTENSIONS)
                    .build();
            List<?> rawExtensions = extensionsReader.read(freemarkerSettings, sink);
            List<String> extensions = new ArrayList<>();
            for (Object entry : rawExtensions) {
                if (entry instanceof String s) {
                    extensions.add(s.toLowerCase(Locale.ROOT));
                }
            }
            if (extensions.isEmpty()) {
                extensions = DEFAULT_EXTENSIONS;
            }
            for (Path root : roots) {
                artifacts.addAll(extractFromRoot(projectRoot, root, extensions, sink, accept));
            }
            if (walk) {
                List<String> walkExtensions = extensions;
                PluginNameWalk.Result walked = PluginNameWalk.walk(
                        projectRoot, name -> hasExtension(name, walkExtensions), Set.of(), roots, accept);
                artifacts.addAll(extractFiles(projectRoot, walked.acceptedFiles(), sink));
            }
        }
        return artifacts;
    }

    @SuppressWarnings("unchecked")
    private static FilePatternSelector resolveFilePatternSelector(
            Map<String, Object> freemarkerSettings, java.util.function.Consumer<Diagnostic> sink) {
        Object fp = freemarkerSettings.get("filePatterns");
        if (!(fp instanceof List<?> rawList)) return null;
        List<String> patterns = rawList.stream()
                .filter(e -> e instanceof String)
                .map(e -> (String) e)
                .toList();
        if (patterns.isEmpty()) return null;
        FilePatternSelector override = FilePatternSelector.of(
                FreeMarkerRetrievalPlugin.PLUGIN_ID, patterns, sink);
        return override != null ? override : DEFAULT_FILE_PATTERN_SELECTOR;
    }

    /** Counts files under root whose filename matches the selector (for zero-match detection). */
    private static int countMatchingFiles(Path root, FilePatternSelector selector) {
        if (!java.nio.file.Files.isDirectory(root)) return 0;
        try (Stream<Path> stream = java.nio.file.Files.walk(root)) {
            return (int) stream.filter(java.nio.file.Files::isRegularFile)
                    .filter(p -> selector.matches(p.getFileName().toString()))
                    .count();
        } catch (IOException ex) {
            return 0;
        }
    }

    /** FR-020 (F-1): one bounded aggregate WARN when configured filePatterns matched zero files. */
    private Diagnostic zeroMatchDiagnostic(List<String> configuredPatterns) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("key", "pluginSettings." + FreeMarkerRetrievalPlugin.PLUGIN_ID + ".filePatterns");
        details.put("configuredPatterns", configuredPatterns);
        return new Diagnostic(
                FreeMarkerRetrievalPlugin.PLUGIN_ID + ".no_roots_match",
                DiagnosticSeverity.WARN,
                "configured filePatterns matched zero files under the resolved roots",
                List.of(), "retrieval-profile.yml", List.of(),
                "Verify that pluginSettings." + FreeMarkerRetrievalPlugin.PLUGIN_ID
                        + ".filePatterns glob patterns match your actual file names; "
                        + "check the resolved roots are correct.",
                GENERATION_ID, PRODUCER, details);
    }

    private Diagnostic redundantSettingDiagnostic() {
        return new Diagnostic(
                "freemarker.redundant_setting",
                DiagnosticSeverity.WARN,
                "Both pluginSettings.freemarker.filePatterns and pluginSettings.freemarker.extensions are configured; "
                        + "filePatterns takes precedence and extensions is ignored.",
                List.of(), "retrieval-profile.yml", List.of(),
                "Remove pluginSettings.freemarker.extensions when filePatterns is set.",
                GENERATION_ID, PRODUCER,
                Map.of("activeKey", "pluginSettings.freemarker.filePatterns",
                        "ignoredKey", "pluginSettings.freemarker.extensions"));
    }

    private List<Artifact> extractFromRootWithSelector(
            Path projectRoot, Path root, FilePatternSelector filePatternSelector,
            java.util.function.Consumer<Diagnostic> sink, java.util.function.Predicate<String> accept) {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> filePatternSelector.matches(p.getFileName().toString()))
                    .filter(p -> accept.test(relativize(projectRoot, p)))
                    .sorted()
                    .forEach(files::add);
        } catch (IOException ex) {
            sink.accept(new Diagnostic(
                    "freemarker.parse_failure",
                    DiagnosticSeverity.WARN,
                    "Failed to walk FreeMarker root: " + relativize(projectRoot, root) + " — " + ex.getMessage(),
                    List.of(), relativize(projectRoot, root), List.of(),
                    "Verify the root exists and is readable; skipping.",
                    GENERATION_ID, PRODUCER, Map.of("root", relativize(projectRoot, root))));
            return List.of();
        }
        return extractFiles(projectRoot, files, sink);
    }

    private List<Artifact> extractFromRoot(
            Path projectRoot, Path root, List<String> extensions, java.util.function.Consumer<Diagnostic> sink,
            java.util.function.Predicate<String> accept) {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> hasExtension(p, extensions))
                    .filter(p -> accept.test(relativize(projectRoot, p)))
                    .sorted()
                    .forEach(files::add);
        } catch (IOException ex) {
            sink.accept(new Diagnostic(
                    "freemarker.parse_failure",
                    DiagnosticSeverity.WARN,
                    "Failed to walk FreeMarker root: " + relativize(projectRoot, root) + " — " + ex.getMessage(),
                    List.of(), relativize(projectRoot, root), List.of(),
                    "Verify the root exists and is readable; skipping.",
                    GENERATION_ID, PRODUCER, Map.of("root", relativize(projectRoot, root))));
            return List.of();
        }
        return extractFiles(projectRoot, files, sink);
    }

    /** The per-file extraction shared by rooted and walked files (feature 466, FR-006). */
    private List<Artifact> extractFiles(Path projectRoot, List<Path> files, java.util.function.Consumer<Diagnostic> sink) {
        List<Artifact> artifacts = new ArrayList<>();
        for (Path file : files) {
            String relative = relativize(projectRoot, file);
            try {
                long size = Files.size(file);
                if (size > MAX_FILE_SIZE_BYTES) {
                    sink.accept(fileTooLargeDiagnostic(relative, size));
                    continue;
                }
                String content = Files.readString(file);
                Artifact artifact = buildArtifact(relative, content, sink);
                if (artifact != null) {
                    artifacts.add(artifact);
                }
            } catch (IOException ex) {
                sink.accept(parseFailureDiagnostic(relative, ex.getMessage()));
            }
        }
        return artifacts;
    }

    private Artifact buildArtifact(String relativePath, String content, java.util.function.Consumer<Diagnostic> sink) {
        List<RegexMatch> matches = RegexExtractorTemplate.apply(content, ALL_PATTERNS);
        if (matches.isEmpty()) {
            sink.accept(emptyTemplateDiagnostic(relativePath, "No FreeMarker tokens matched."));
            return null;
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("formActions", buildFormActions(matches));
        fields.put("formFields", buildSimpleEntries(matches, "formField", "name"));
        fields.put("includes", buildSimpleEntries(matches, "include", "path"));
        fields.put("imports", buildSimpleEntries(matches, "import", "path"));
        fields.put("macros", buildSimpleEntries(matches, "macro", "name"));
        fields.put("modelVars", buildModelVars(matches));
        fields.put("securityExpressions", buildSimpleEntries(matches, "securityExpression", "expression"));
        fields.put("scriptRefs", buildSimpleEntries(matches, "scriptRef", "src"));

        int totalLines = countLines(content);
        Evidence evidence = new Evidence(PRODUCER, relativePath, 1, totalLines,
                snippet(content), "FreeMarker template extracted by FreeMarkerTemplateExtractor",
                Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
        String fileName = relativePath.contains("/")
                ? relativePath.substring(relativePath.lastIndexOf('/') + 1)
                : relativePath;
        return new Artifact(
                FreeMarkerRetrievalPlugin.TEMPLATE_KIND + ":" + relativePath,
                FreeMarkerRetrievalPlugin.TEMPLATE_KIND,
                "root",
                fileName,
                relativePath,
                "FreeMarker template " + fileName,
                content,
                relativePath,
                fields,
                PRODUCER,
                GENERATION_ID,
                List.of(evidence));
    }

    private List<Map<String, Object>> buildFormActions(List<RegexMatch> matches) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (RegexMatch m : matches) {
            if (!"formAction".equals(m.patternName())) continue;
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("action", m.groups().get(0));
            entry.put("method", m.groups().size() > 1 && m.groups().get(1) != null ? m.groups().get(1) : "GET");
            entry.put("line", m.lineNumber());
            out.add(entry);
        }
        out.sort(Comparator.<Map<String,Object>>comparingInt(e -> (int) e.get("line")));
        return out;
    }

    private List<Map<String, Object>> buildSimpleEntries(List<RegexMatch> matches, String patternName, String valueKey) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (RegexMatch m : matches) {
            if (!patternName.equals(m.patternName())) continue;
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put(valueKey, m.groups().get(0));
            entry.put("line", m.lineNumber());
            out.add(entry);
        }
        out.sort(Comparator.<Map<String,Object>>comparingInt(e -> (int) e.get("line")));
        return out;
    }

    private List<Map<String, Object>> buildModelVars(List<RegexMatch> matches) {
        Map<String, Map<String, Object>> firstOccurrence = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (RegexMatch m : matches) {
            if (!"modelVar".equals(m.patternName())) continue;
            String name = m.groups().get(0).trim();
            if (name.isEmpty()) continue;
            String key = name.toLowerCase(Locale.ROOT);
            if (!firstOccurrence.containsKey(key)) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", name);
                entry.put("line", m.lineNumber());
                firstOccurrence.put(key, entry);
            }
        }
        return new ArrayList<>(firstOccurrence.values());
    }

    private Diagnostic fileTooLargeDiagnostic(String relativePath, long observedSize) {
        return new Diagnostic(
                "freemarker.file_too_large",
                DiagnosticSeverity.INFO,
                "Skipped FreeMarker template " + relativePath
                        + ": file size " + observedSize + " bytes exceeds cap " + MAX_FILE_SIZE_BYTES + ".",
                List.of(), relativePath, List.of(),
                "Reduce template size or move large fixtures outside the configured roots.",
                GENERATION_ID, PRODUCER,
                Map.of("path", relativePath, "observedSize", observedSize, "cap", MAX_FILE_SIZE_BYTES));
    }

    private Diagnostic emptyTemplateDiagnostic(String relativePath, String reason) {
        return new Diagnostic(
                "freemarker.empty_template",
                DiagnosticSeverity.INFO,
                "Skipped FreeMarker template " + relativePath + ": " + reason,
                List.of(), relativePath, List.of(),
                "Verify the file is intentional; remove or move it if not a template.",
                GENERATION_ID, PRODUCER, Map.of("path", relativePath));
    }

    private Diagnostic parseFailureDiagnostic(String relativePath, String reason) {
        return new Diagnostic(
                "freemarker.parse_failure",
                DiagnosticSeverity.WARN,
                "Failed to read FreeMarker template " + relativePath + ": " + reason,
                List.of(), relativePath, List.of(),
                "Verify the file exists and is readable; skipping.",
                GENERATION_ID, PRODUCER, Map.of("path", relativePath));
    }

    private static boolean hasExtension(Path path, List<String> extensions) {
        return hasExtension(path.getFileName().toString(), extensions);
    }

    private static boolean hasExtension(String fileName, List<String> extensions) {
        String name = fileName.toLowerCase(Locale.ROOT);
        for (String ext : extensions) {
            if (name.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    private static String relativize(Path projectRoot, Path file) {
        try {
            return projectRoot.toAbsolutePath().normalize()
                    .relativize(file.toAbsolutePath().normalize())
                    .toString().replace('\\', '/');
        } catch (IllegalArgumentException ex) {
            return file.toString().replace('\\', '/');
        }
    }

    private static int countLines(String content) {
        int n = 1;
        for (int i = 0; i < content.length(); i++) {
            if (content.charAt(i) == '\n') n++;
        }
        return n;
    }

    private static String snippet(String content) {
        return content.length() <= 200 ? content : content.substring(0, 200);
    }
}
