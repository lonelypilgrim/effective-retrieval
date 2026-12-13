package io.effective.retrieval.plugin.js;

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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

final class JavaScriptFileExtractor {

    /** D5 default — covers large enterprise corpus workspace.js (275 KB) with 100% headroom; rejects bundled vendor blobs. */
    static final long DEFAULT_MAX_FILE_SIZE_BYTES = 512L * 1024L;
    static final long HARD_CAP_BYTES = 10L * 1024L * 1024L;

    /** Maven layout + large enterprise corpus convention (src/main/static/js confirmed in large enterprise corpus retrieval-profile.yml). */
    private static final List<String> DEFAULT_ROOTS = List.of(
            "src/main/webapp", "src/main/resources/static", "src/main/static");
    /** 057 FR-014: JS/TS family by default (was .js only) — overridable via javascript.extensions. */
    private static final List<String> DEFAULT_EXTENSIONS = List.of(
            ".js", ".mjs", ".cjs", ".jsx", ".ts", ".tsx");
    // Feature 100: default filePatterns selector (maps the DEFAULT_EXTENSIONS family to globs).
    private static final FilePatternSelector DEFAULT_FILE_PATTERN_SELECTOR =
            FilePatternSelector.defaultOf(List.of("*.js", "*.mjs", "*.cjs", "*.jsx", "*.ts", "*.tsx"));

    /**
     * Feature 466 (FR-002): a walked JS-family file needs a directory strictly below the project root
     * with one of these names. They are the leaf names of {@link #DEFAULT_ROOTS}; a closed set.
     */
    static final Set<String> WALK_ANCESTOR_NAMES = Set.of("webapp", "static");

    private static final String PRODUCER = "javascript";
    private static final String GENERATION_ID = "artifacts-1";

    private static final NamedPattern FUNCTION_DECL_PATTERN = new NamedPattern(
            "functionDecl",
            Pattern.compile("function\\s+(\\w+)\\s*\\("));
    private static final NamedPattern AJAX_URL_PATTERN = new NamedPattern(
            "ajaxUrl",
            // $.ajax({url:"..."} or $.get("...") or $.post("...") or fetch("...")
            Pattern.compile("(?:\\$\\.(?:ajax|get|post|getJSON)\\s*\\(\\s*\\{?\\s*url\\s*:\\s*[\"']([^\"']+)[\"']"
                    + "|\\$\\.(?:get|post|getJSON)\\s*\\(\\s*[\"']([^\"']+)[\"']"
                    + "|fetch\\s*\\(\\s*[\"']([^\"']+)[\"'])"));
    private static final NamedPattern JQUERY_SELECTOR_PATTERN = new NamedPattern(
            "jquerySelector",
            // $("#id") or $(".class") or $("tag.class")
            Pattern.compile("\\$\\s*\\(\\s*[\"']([#.][^\"']+|[A-Za-z][^\"']*)[\"']\\s*\\)"));
    private static final NamedPattern DATA_KEY_PATTERN = new NamedPattern(
            "dataKey",
            Pattern.compile("\\.data\\s*\\(\\s*[\"']([^\"']+)[\"']"));
    private static final NamedPattern ES6_IMPORT_PATTERN = new NamedPattern(
            "es6Import",
            // Captures the module specifier from common ES6 import forms:
            //   import { x } from "mod"
            //   import name from "mod"
            //   import * as ns from "mod"
            //   import name, { x } from "mod"
            // Lookbehind (not a consuming char) so the match starts AT `import` → correct line number.
            Pattern.compile("(?<![\\w$])import\\s+[^\"';]+?\\s+from\\s+[\"']([^\"']+)[\"']"));

    // 057 US3 (C): modern symbol forms.
    private static final NamedPattern FUNCTION_EXPR_PATTERN = new NamedPattern(
            "functionExpr",
            Pattern.compile("(?:const|let|var)\\s+(\\w+)\\s*=\\s*(?:async\\s+)?function\\b"));
    private static final NamedPattern ARROW_FN_PATTERN = new NamedPattern(
            "arrowFn",
            // const f = (..) => ... | const f = async x => ... | const f = x => ...
            Pattern.compile("(?:const|let|var)\\s+(\\w+)\\s*=\\s*(?:async\\s+)?(?:\\([^()]*\\)|\\w+)\\s*=>"));
    private static final NamedPattern CLASS_PATTERN = new NamedPattern(
            "class",
            Pattern.compile("\\bclass\\s+(\\w+)"));
    // Method signatures at line start (MULTILINE); class-scoping is applied separately so
    // object-literal shorthand outside a class body is excluded (FR-009).
    private static final NamedPattern CLASS_METHOD_PATTERN = new NamedPattern(
            "classMethod",
            Pattern.compile("(?m)^[ \\t]*(?:static\\s+)?(?:async\\s+)?(?:get\\s+|set\\s+)?"
                    + "([A-Za-z_$][\\w$]*)\\s*\\([^()\\n]*\\)[ \\t]*\\{"));

    // 057 US4 (D): CommonJS + dynamic import specifiers (es6 import handled by ES6_IMPORT_PATTERN).
    private static final NamedPattern REQUIRE_PATTERN = new NamedPattern(
            "requireImport",
            Pattern.compile("require\\s*\\(\\s*[\"']([^\"']+)[\"']"));
    private static final NamedPattern DYNAMIC_IMPORT_PATTERN = new NamedPattern(
            "dynamicImport",
            Pattern.compile("(?<![.\\w$])import\\s*\\(\\s*[\"']([^\"']+)[\"']"));

    /** Names never treated as class methods. */
    private static final java.util.Set<String> METHOD_EXCLUDED = java.util.Set.of(
            "if", "for", "while", "switch", "catch", "return", "do", "else", "try",
            "with", "function", "constructor", "super");
    private static final Pattern CLASS_DECL_FOR_RANGE = Pattern.compile("\\bclass\\s+\\w+");

    private static final List<NamedPattern> ALL_PATTERNS = List.of(
            FUNCTION_DECL_PATTERN, FUNCTION_EXPR_PATTERN, ARROW_FN_PATTERN,
            CLASS_PATTERN, CLASS_METHOD_PATTERN, AJAX_URL_PATTERN, JQUERY_SELECTOR_PATTERN,
            DATA_KEY_PATTERN, ES6_IMPORT_PATTERN, REQUIRE_PATTERN, DYNAMIC_IMPORT_PATTERN);

    @SuppressWarnings("unchecked")
    List<Artifact> extract(Path projectRoot, ProjectProfile profile, java.util.function.Consumer<Diagnostic> sink) {
        return extract(projectRoot, profile, sink, relativePath -> true);
    }

    // Feature 098: file-selection predicate threaded from ExtractionContext.accepts (filter before read).
    List<Artifact> extract(Path projectRoot, ProjectProfile profile, java.util.function.Consumer<Diagnostic> sink,
            java.util.function.Predicate<String> accept) {
        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, JavaScriptRetrievalPlugin.PLUGIN_ID, projectRoot, DEFAULT_ROOTS, sink,
                ProjectProfileRootKinds.WEB_RESOURCE,
                ProjectProfileRootKinds.RESOURCE_MAIN);
        List<Path> roots = scope.includedPaths();
        // Feature 466 (FR-002, FR-004): scripts under a webapp/static directory outside the resolved
        // roots are walked and appended, unless a valid pluginSettings.javascript.roots is set.
        boolean walk = !scope.fromPluginSettings();

        Map<String, Object> pluginSettings = profile == null ? Map.of() : profile.pluginSettings();
        Map<String, Object> jsSettings = pluginSettings != null
                && pluginSettings.get(JavaScriptRetrievalPlugin.PLUGIN_ID) instanceof Map<?, ?> map
                ? (Map<String, Object>) map
                : Map.of();

        long maxFileSize = readMaxFileSize(jsSettings, sink);

        // Feature 100: filePatterns takes precedence over extensions (FR-006).
        FilePatternSelector filePatternSelector = resolveFilePatternSelector(jsSettings, sink);

        List<Artifact> artifacts = new ArrayList<>();
        if (filePatternSelector != null) {
            // filePatterns is active — check if extensions is also set (redundant_setting)
            if (jsSettings.containsKey("extensions")) {
                sink.accept(redundantSettingDiagnostic());
            }
            int totalMatchingFiles = 0;
            for (Path root : roots) {
                artifacts.addAll(extractFromRootWithSelector(projectRoot, root, filePatternSelector, maxFileSize, sink, accept));
                totalMatchingFiles += countMatchingFiles(root, filePatternSelector);
            }
            if (walk) {
                PluginNameWalk.Result walked = PluginNameWalk.walk(
                        projectRoot, filePatternSelector::matches, WALK_ANCESTOR_NAMES, roots, accept);
                artifacts.addAll(extractFiles(projectRoot, walked.acceptedFiles(), maxFileSize, sink));
                // FR-008: walk admissions count before accept, as countMatchingFiles counts rooted files.
                totalMatchingFiles += walked.admittedCount();
            }
            // FR-020 (F-1): configured filePatterns matched zero files — operator trap diagnostic.
            // Emit ONLY when ≥1 root was scanned and configured patterns matched nothing.
            if (!roots.isEmpty() && totalMatchingFiles == 0) {
                Object fp = jsSettings.get("filePatterns");
                List<String> configuredPatterns = (fp instanceof List<?> rawList)
                        ? rawList.stream().filter(e -> e instanceof String).map(e -> (String) e).toList()
                        : List.of();
                sink.accept(zeroMatchDiagnostic(configuredPatterns));
            }
        } else {
            List<String> extensions = readExtensions(jsSettings, sink);
            for (Path root : roots) {
                artifacts.addAll(extractFromRoot(projectRoot, root, extensions, maxFileSize, sink, accept));
            }
            if (walk) {
                PluginNameWalk.Result walked = PluginNameWalk.walk(
                        projectRoot, name -> hasExtension(name, extensions), WALK_ANCESTOR_NAMES, roots, accept);
                artifacts.addAll(extractFiles(projectRoot, walked.acceptedFiles(), maxFileSize, sink));
            }
        }
        return artifacts;
    }

    @SuppressWarnings("unchecked")
    private static FilePatternSelector resolveFilePatternSelector(
            Map<String, Object> jsSettings, java.util.function.Consumer<Diagnostic> sink) {
        Object fp = jsSettings.get("filePatterns");
        if (!(fp instanceof List<?> rawList)) return null;
        List<String> patterns = rawList.stream()
                .filter(e -> e instanceof String)
                .map(e -> (String) e)
                .toList();
        if (patterns.isEmpty()) return null;
        FilePatternSelector override = FilePatternSelector.of(
                JavaScriptRetrievalPlugin.PLUGIN_ID, patterns, sink);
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
        java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("key", "pluginSettings." + JavaScriptRetrievalPlugin.PLUGIN_ID + ".filePatterns");
        details.put("configuredPatterns", configuredPatterns);
        return new Diagnostic(
                JavaScriptRetrievalPlugin.PLUGIN_ID + ".no_roots_match",
                DiagnosticSeverity.WARN,
                "configured filePatterns matched zero files under the resolved roots",
                List.of(), "retrieval-profile.yml", List.of(),
                "Verify that pluginSettings." + JavaScriptRetrievalPlugin.PLUGIN_ID
                        + ".filePatterns glob patterns match your actual file names; "
                        + "check the resolved roots are correct.",
                GENERATION_ID, PRODUCER, details);
    }

    private Diagnostic redundantSettingDiagnostic() {
        return new Diagnostic(
                "javascript.redundant_setting",
                DiagnosticSeverity.WARN,
                "Both pluginSettings.javascript.filePatterns and pluginSettings.javascript.extensions are configured; "
                        + "filePatterns takes precedence and extensions is ignored.",
                List.of(), "retrieval-profile.yml", List.of(),
                "Remove pluginSettings.javascript.extensions when filePatterns is set.",
                GENERATION_ID, PRODUCER,
                Map.of("activeKey", "pluginSettings.javascript.filePatterns",
                        "ignoredKey", "pluginSettings.javascript.extensions"));
    }

    private List<Artifact> extractFromRootWithSelector(Path projectRoot, Path root,
            FilePatternSelector filePatternSelector, long maxFileSize,
            java.util.function.Consumer<Diagnostic> sink, java.util.function.Predicate<String> accept) {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> filePatternSelector.matches(p.getFileName().toString()))
                    .filter(p -> accept.test(relativize(projectRoot, p)))
                    .sorted()
                    .forEach(files::add);
        } catch (IOException ex) {
            sink.accept(parseFailureDiagnostic(relativize(projectRoot, root),
                    "Failed to walk root: " + ex.getMessage()));
            return List.of();
        }
        return extractFiles(projectRoot, files, maxFileSize, sink);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<String> readExtensions(Map<String, Object> jsSettings,
                                               java.util.function.Consumer<Diagnostic> sink) {
        PluginSettingsReader<List> reader = PluginSettingsReader.<List>builder(JavaScriptRetrievalPlugin.PLUGIN_ID)
                .key("extensions")
                .type(List.class, raw -> (List) raw)
                .defaultValue((List) DEFAULT_EXTENSIONS)
                .build();
        List<?> raw = reader.read(jsSettings, sink);
        List<String> normalized = new ArrayList<>();
        for (Object entry : raw) {
            if (entry instanceof String s && !s.isBlank()) {
                normalized.add(s.toLowerCase(Locale.ROOT));
            }
        }
        return normalized.isEmpty() ? DEFAULT_EXTENSIONS : normalized;
    }

    private static long readMaxFileSize(Map<String, Object> jsSettings,
                                        java.util.function.Consumer<Diagnostic> sink) {
        Object raw = jsSettings.get("maxFileSizeBytes");
        if (raw == null) return DEFAULT_MAX_FILE_SIZE_BYTES;
        long parsed;
        try {
            if (raw instanceof Number n) {
                parsed = n.longValue();
            } else if (raw instanceof String s) {
                parsed = Long.parseLong(s.trim());
            } else {
                throw new IllegalArgumentException("must be a number");
            }
        } catch (RuntimeException ex) {
            sink.accept(new Diagnostic("javascript.malformed_settings", DiagnosticSeverity.WARN,
                    "javascript.maxFileSizeBytes is not a valid number: " + raw + " — using default "
                            + DEFAULT_MAX_FILE_SIZE_BYTES,
                    List.of(), "retrieval-profile.yml", List.of(),
                    "Set javascript.maxFileSizeBytes to a positive integer.",
                    GENERATION_ID, PRODUCER, Map.of("rejectedValue", String.valueOf(raw))));
            return DEFAULT_MAX_FILE_SIZE_BYTES;
        }
        if (parsed <= 0 || parsed > HARD_CAP_BYTES) {
            sink.accept(new Diagnostic("javascript.malformed_settings", DiagnosticSeverity.WARN,
                    "javascript.maxFileSizeBytes " + parsed + " out of range [1.." + HARD_CAP_BYTES
                            + "]; using default " + DEFAULT_MAX_FILE_SIZE_BYTES,
                    List.of(), "retrieval-profile.yml", List.of(),
                    "Set javascript.maxFileSizeBytes to a positive integer not exceeding " + HARD_CAP_BYTES,
                    GENERATION_ID, PRODUCER, Map.of("rejectedValue", String.valueOf(parsed))));
            return DEFAULT_MAX_FILE_SIZE_BYTES;
        }
        return parsed;
    }

    private List<Artifact> extractFromRoot(Path projectRoot, Path root, List<String> extensions,
                                           long maxFileSize, java.util.function.Consumer<Diagnostic> sink,
                                           java.util.function.Predicate<String> accept) {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> hasExtension(p, extensions))
                    .filter(p -> accept.test(relativize(projectRoot, p)))
                    .sorted()
                    .forEach(files::add);
        } catch (IOException ex) {
            sink.accept(parseFailureDiagnostic(relativize(projectRoot, root),
                    "Failed to walk root: " + ex.getMessage()));
            return List.of();
        }
        return extractFiles(projectRoot, files, maxFileSize, sink);
    }

    /** The per-file extraction shared by rooted and walked files (feature 466, FR-006). */
    private List<Artifact> extractFiles(Path projectRoot, List<Path> files, long maxFileSize,
                                        java.util.function.Consumer<Diagnostic> sink) {
        List<Artifact> artifacts = new ArrayList<>();
        for (Path file : files) {
            String relative = relativize(projectRoot, file);
            try {
                long size = Files.size(file);
                if (size > maxFileSize) {
                    sink.accept(fileTooLargeDiagnostic(relative, size, maxFileSize));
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

    private Artifact buildArtifact(String relativePath, String content,
                                   java.util.function.Consumer<Diagnostic> sink) {
        if (content == null || content.isBlank()) {
            sink.accept(emptyFileDiagnostic(relativePath));
            return null;
        }
        List<RegexMatch> matches = RegexExtractorTemplate.apply(content, ALL_PATTERNS);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("functions", buildFunctions(matches, content));
        fields.put("classes", buildSimpleEntries(matches, "class", "name"));
        fields.put("language", languageFor(relativePath));
        fields.put("ajaxUrls", buildAjaxUrls(matches));
        fields.put("jquerySelectors", buildSimpleEntries(matches, "jquerySelector", "selector"));
        fields.put("dataKeys", buildSimpleEntries(matches, "dataKey", "key"));
        fields.put("es6Imports", buildSimpleEntries(matches, "es6Import", "module"));
        fields.put("moduleImports", buildModuleImports(matches));
        fields.put("sizeBytes", content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);

        int totalLines = countLines(content);
        Evidence evidence = new Evidence(PRODUCER, relativePath, 1, totalLines,
                "", "JavaScript file extracted by JavaScriptFileExtractor",
                Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
        String fileName = relativePath.contains("/")
                ? relativePath.substring(relativePath.lastIndexOf('/') + 1)
                : relativePath;
        return new Artifact(
                JavaScriptRetrievalPlugin.FILE_KIND + ":" + relativePath,
                JavaScriptRetrievalPlugin.FILE_KIND,
                "root",
                fileName,
                relativePath,
                "JavaScript file " + fileName,
                content.length() > 4096 ? content.substring(0, 4096) : content,
                relativePath,
                fields,
                PRODUCER,
                GENERATION_ID,
                List.of(evidence));
    }

    private List<Map<String, Object>> buildSimpleEntries(List<RegexMatch> matches, String patternName, String valueKey) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (RegexMatch m : matches) {
            if (!patternName.equals(m.patternName())) continue;
            String value = m.groups().get(0);
            if (value == null || value.isBlank()) continue;
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put(valueKey, value);
            entry.put("line", m.lineNumber());
            out.add(entry);
        }
        out.sort(Comparator.<Map<String,Object>>comparingInt(e -> (int) e.get("line")));
        return out;
    }

    private List<Map<String, Object>> buildAjaxUrls(List<RegexMatch> matches) {
        // AJAX URL pattern has 3 alternation groups; collect first non-null.
        List<Map<String, Object>> out = new ArrayList<>();
        for (RegexMatch m : matches) {
            if (!"ajaxUrl".equals(m.patternName())) continue;
            String url = m.groups().stream()
                    .filter(g -> g != null && !g.isBlank())
                    .findFirst().orElse(null);
            if (url == null) continue;
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("url", url);
            entry.put("line", m.lineNumber());
            out.add(entry);
        }
        out.sort(Comparator.<Map<String,Object>>comparingInt(e -> (int) e.get("line")));
        return out;
    }

    private List<Map<String, Object>> buildFunctions(List<RegexMatch> matches, String content) {
        int[][] classRanges = classBodyRanges(content);
        LinkedHashMap<String, Map<String, Object>> byKey = new LinkedHashMap<>();
        // Order matters: declaration/expression/arrow are recorded before method so a
        // `function foo(){}` captured by both functionDecl and classMethod keeps kind=declaration.
        addFunctions(byKey, matches, "functionDecl", "declaration", classRanges, false);
        addFunctions(byKey, matches, "functionExpr", "expression", classRanges, false);
        addFunctions(byKey, matches, "arrowFn", "arrow", classRanges, false);
        addFunctions(byKey, matches, "classMethod", "method", classRanges, true);
        List<Map<String, Object>> out = new ArrayList<>(byKey.values());
        out.sort(Comparator.comparingInt(e -> (int) e.get("line")));
        return out;
    }

    private void addFunctions(Map<String, Map<String, Object>> byKey, List<RegexMatch> matches,
                              String patternName, String kind, int[][] classRanges, boolean requireInClass) {
        for (RegexMatch m : matches) {
            if (!patternName.equals(m.patternName())) continue;
            String name = m.groups().isEmpty() ? null : m.groups().get(0);
            if (name == null || name.isBlank()) continue;
            if (requireInClass) {
                if (METHOD_EXCLUDED.contains(name)) continue;
                if (!isInClassBody(m.startOffset(), classRanges)) continue; // excludes object-literal shorthand
            }
            String key = name + "@" + m.lineNumber();
            if (byKey.containsKey(key)) continue; // dedup; earlier kind precedence
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", name);
            entry.put("line", m.lineNumber());
            entry.put("kind", kind);
            byKey.put(key, entry);
        }
    }

    private List<Map<String, Object>> buildModuleImports(List<RegexMatch> matches) {
        List<Map<String, Object>> out = new ArrayList<>();
        collectModule(out, matches, "es6Import", "es6");
        collectModule(out, matches, "requireImport", "require");
        collectModule(out, matches, "dynamicImport", "dynamic");
        out.sort(Comparator.comparingInt(e -> (int) e.get("line")));
        return out;
    }

    private void collectModule(List<Map<String, Object>> out, List<RegexMatch> matches,
                               String patternName, String syntax) {
        for (RegexMatch m : matches) {
            if (!patternName.equals(m.patternName())) continue;
            String spec = m.groups().stream()
                    .filter(g -> g != null && !g.isBlank()).findFirst().orElse(null);
            if (spec == null) continue;
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("specifier", spec);
            e.put("line", m.lineNumber());
            e.put("syntax", syntax);
            out.add(e);
        }
    }

    private static String languageFor(String relativePath) {
        String p = relativePath.toLowerCase(Locale.ROOT);
        if (p.endsWith(".ts")) return "typescript";
        if (p.endsWith(".tsx")) return "tsx";
        if (p.endsWith(".jsx")) return "jsx";
        return "javascript";
    }

    /**
     * Offset ranges [bodyOpenBrace, bodyCloseBrace] of each {@code class X { ... }} body.
     * Brace matching is lexical and NOT string/comment aware: a {@code &#123;} or
     * {@code &#125;} inside a string literal, template literal, or comment can skew the
     * range. This is an accepted heuristic limitation for INFERRED-quality symbol
     * metadata (a JS parser is out of scope per specs/057 research R5); it only
     * affects which lines are tagged {@code kind=method}, never artifact identity.
     */
    private static int[][] classBodyRanges(String content) {
        List<int[]> ranges = new ArrayList<>();
        Matcher cm = CLASS_DECL_FOR_RANGE.matcher(content);
        while (cm.find()) {
            int brace = content.indexOf('{', cm.end());
            if (brace < 0) continue;
            int depth = 0;
            for (int i = brace; i < content.length(); i++) {
                char c = content.charAt(i);
                if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0) {
                        ranges.add(new int[]{brace, i});
                        break;
                    }
                }
            }
        }
        return ranges.toArray(new int[0][]);
    }

    private static boolean isInClassBody(int offset, int[][] ranges) {
        for (int[] r : ranges) {
            if (offset > r[0] && offset < r[1]) return true;
        }
        return false;
    }

    private Diagnostic fileTooLargeDiagnostic(String relativePath, long observedSize, long cap) {
        return new Diagnostic("javascript.file_too_large", DiagnosticSeverity.INFO,
                "Skipped JavaScript file " + relativePath + ": size " + observedSize
                        + " bytes exceeds cap " + cap + " bytes.",
                List.of(), relativePath, List.of(),
                "Raise javascript.maxFileSizeBytes in retrieval-profile.yml or relocate the file.",
                GENERATION_ID, PRODUCER,
                Map.of("path", relativePath, "observedSize", observedSize, "cap", cap));
    }

    private Diagnostic emptyFileDiagnostic(String relativePath) {
        return new Diagnostic("javascript.empty_file", DiagnosticSeverity.INFO,
                "Skipped empty JavaScript file " + relativePath,
                List.of(), relativePath, List.of(),
                "Verify the file is intentional; remove it if not.",
                GENERATION_ID, PRODUCER, Map.of("path", relativePath));
    }

    private Diagnostic parseFailureDiagnostic(String relativePath, String reason) {
        return new Diagnostic("javascript.parse_failure", DiagnosticSeverity.WARN,
                "Failed to read JavaScript file " + relativePath + ": " + reason,
                List.of(), relativePath, List.of(),
                "Verify file permissions and content; skipping.",
                GENERATION_ID, PRODUCER, Map.of("path", relativePath));
    }

    private static boolean hasExtension(Path path, List<String> extensions) {
        return hasExtension(path.getFileName().toString(), extensions);
    }

    private static boolean hasExtension(String fileName, List<String> extensions) {
        String name = fileName.toLowerCase(Locale.ROOT);
        for (String ext : extensions) {
            if (name.endsWith(ext)) return true;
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
}
