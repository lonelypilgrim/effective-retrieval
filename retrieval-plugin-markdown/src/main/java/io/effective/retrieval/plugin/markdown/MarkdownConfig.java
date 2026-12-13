package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Feature 161 (FR-027) — the self-describing, profile-overridable Markdown plugin configuration. The
 * {@link #CONFIG_KEYS} schema is declared on the {@link MarkdownRetrievalPlugin} descriptor; an unknown
 * {@code pluginSettings.markdown.*} key emits a {@code markdown.unknown_setting} WARN.
 */
final class MarkdownConfig {

    static final String PLUGIN_ID = "markdown";

    static final String CFG_DOCS_ROOTS = "docsRoots";
    static final String CFG_FILE_PATTERNS = "filePatterns";
    static final String CFG_MAX_HEADING_DEPTH = "maxHeadingDepth";
    static final String CFG_SECTION_BODY_CAP = "sectionBodyCharCap";
    static final String CFG_FILE_BODY_CAP = "fileBodyCharCap";
    static final String CFG_FILE_BYTE_CAP = "fileByteCap";
    static final String CFG_REFERENCE_CAP = "referenceCap";
    static final String CFG_DEFAULT_DOC_KIND = "defaultDocKind";
    static final String CFG_DEFAULT_DOC_STATUS = "defaultDocStatus";
    static final String CFG_INCLUDE_ARCHIVED = "includeArchived";
    static final String CFG_INCLUDE_REJECTED = "includeRejected";
    static final String CFG_DOCS_RULES = "docs.rules";

    static final List<String> DEFAULT_DOCS_ROOTS =
            List.of("README.md", "docs", "CHANGELOG.md");
    static final List<String> DEFAULT_FILE_PATTERNS = List.of("*.md", "*.markdown");
    static final int DEFAULT_MAX_HEADING_DEPTH = 3;
    static final int DEFAULT_SECTION_BODY_CAP = 5000;
    static final int DEFAULT_FILE_BODY_CAP = 8000;
    static final long DEFAULT_FILE_BYTE_CAP = 2_000_000L;
    static final int DEFAULT_REFERENCE_CAP = 50;
    static final String DEFAULT_DOC_KIND = "unknown";
    static final String DEFAULT_DOC_STATUS = "active";
    static final boolean DEFAULT_INCLUDE_ARCHIVED = false;
    static final boolean DEFAULT_INCLUDE_REJECTED = false;

    private static final Set<String> KNOWN_SETTINGS = Set.of(
            CFG_DOCS_ROOTS, CFG_FILE_PATTERNS, CFG_MAX_HEADING_DEPTH, CFG_SECTION_BODY_CAP,
            CFG_FILE_BODY_CAP, CFG_FILE_BYTE_CAP, CFG_REFERENCE_CAP, CFG_DEFAULT_DOC_KIND,
            CFG_DEFAULT_DOC_STATUS, CFG_INCLUDE_ARCHIVED, CFG_INCLUDE_REJECTED, CFG_DOCS_RULES);

    static final List<PluginConfigKey> CONFIG_KEYS = List.of(
            new PluginConfigKey(CFG_DOCS_ROOTS, "list<string>", DEFAULT_DOCS_ROOTS,
                    "Docs roots/files to scan (default auto-detect: README.md, docs/, CHANGELOG.md, "
                            + "module READMEs)."),
            new PluginConfigKey(CFG_FILE_PATTERNS, "list<string>", DEFAULT_FILE_PATTERNS,
                    "File NAME glob patterns for Markdown files (default: *.md, *.markdown)."),
            new PluginConfigKey(CFG_MAX_HEADING_DEPTH, "number", DEFAULT_MAX_HEADING_DEPTH,
                    "Max heading level that starts a section (default 3 = H1/H2/H3; deeper folds in)."),
            new PluginConfigKey(CFG_SECTION_BODY_CAP, "number", DEFAULT_SECTION_BODY_CAP,
                    "Max chars of a section body before truncation (default 5000)."),
            new PluginConfigKey(CFG_FILE_BODY_CAP, "number", DEFAULT_FILE_BODY_CAP,
                    "Max chars of a whole-file body before truncation (default 8000)."),
            new PluginConfigKey(CFG_FILE_BYTE_CAP, "number", DEFAULT_FILE_BYTE_CAP,
                    "Max bytes of a Markdown file before skip (default 2000000)."),
            new PluginConfigKey(CFG_REFERENCE_CAP, "number", DEFAULT_REFERENCE_CAP,
                    "Max doc.references links (and codeRefs entries) per section (default 50)."),
            new PluginConfigKey(CFG_DEFAULT_DOC_KIND, "string", DEFAULT_DOC_KIND,
                    "docKind when no rule/frontmatter/path detection matches (default unknown)."),
            new PluginConfigKey(CFG_DEFAULT_DOC_STATUS, "string", DEFAULT_DOC_STATUS,
                    "docStatus when no rule/frontmatter/path detection matches (default active)."),
            new PluginConfigKey(CFG_INCLUDE_ARCHIVED, "string", DEFAULT_INCLUDE_ARCHIVED,
                    "Index archived docs as labelled artifacts instead of skipping them (default false)."),
            new PluginConfigKey(CFG_INCLUDE_REJECTED, "string", DEFAULT_INCLUDE_REJECTED,
                    "Index rejected docs as labelled artifacts instead of skipping them (default false)."),
            new PluginConfigKey(CFG_DOCS_RULES, "list<string>", List.of(),
                    "Ordered classification rules (path glob → docKind/docStatus/exclude/"
                            + "docStatusFromFrontmatter); first match wins."));

    final List<String> docsRoots;
    final List<String> filePatterns;
    final int maxHeadingDepth;
    final int sectionBodyCharCap;
    final int fileBodyCharCap;
    final long fileByteCap;
    final int referenceCap;
    final DocKind defaultDocKind;
    final DocStatus defaultDocStatus;
    final boolean includeArchived;
    final boolean includeRejected;
    final List<DocRule> rules;

    private MarkdownConfig(List<String> docsRoots, List<String> filePatterns, int maxHeadingDepth,
            int sectionBodyCharCap, int fileBodyCharCap, long fileByteCap, int referenceCap,
            DocKind defaultDocKind, DocStatus defaultDocStatus, boolean includeArchived,
            boolean includeRejected, List<DocRule> rules) {
        this.docsRoots = docsRoots;
        this.filePatterns = filePatterns;
        this.maxHeadingDepth = maxHeadingDepth;
        this.sectionBodyCharCap = sectionBodyCharCap;
        this.fileBodyCharCap = fileBodyCharCap;
        this.fileByteCap = fileByteCap;
        this.referenceCap = referenceCap;
        this.defaultDocKind = defaultDocKind;
        this.defaultDocStatus = defaultDocStatus;
        this.includeArchived = includeArchived;
        this.includeRejected = includeRejected;
        this.rules = rules;
    }

    @SuppressWarnings("unchecked")
    static MarkdownConfig read(ExtractionContext context) {
        ProjectProfile profile = context.projectProfile();
        Map<String, Object> settings = Map.of();
        if (profile != null && profile.pluginSettings() != null) {
            Object scoped = profile.pluginSettings().get(PLUGIN_ID);
            if (scoped instanceof Map<?, ?> map) {
                settings = (Map<String, Object>) map;
            }
        }
        for (String key : settings.keySet()) {
            if (!KNOWN_SETTINGS.contains(key)) {
                context.emit(unknownSetting(key));
            }
        }
        List<String> docsRoots = stringList(settings.get(CFG_DOCS_ROOTS), DEFAULT_DOCS_ROOTS);
        List<String> filePatterns = stringList(settings.get(CFG_FILE_PATTERNS), DEFAULT_FILE_PATTERNS);
        int maxDepth = intOf(settings.get(CFG_MAX_HEADING_DEPTH), DEFAULT_MAX_HEADING_DEPTH,
                CFG_MAX_HEADING_DEPTH, context);
        int sectionCap = intOf(settings.get(CFG_SECTION_BODY_CAP), DEFAULT_SECTION_BODY_CAP,
                CFG_SECTION_BODY_CAP, context);
        int fileCap = intOf(settings.get(CFG_FILE_BODY_CAP), DEFAULT_FILE_BODY_CAP,
                CFG_FILE_BODY_CAP, context);
        long byteCap = longOf(settings.get(CFG_FILE_BYTE_CAP), DEFAULT_FILE_BYTE_CAP,
                CFG_FILE_BYTE_CAP, context);
        int refCap = intOf(settings.get(CFG_REFERENCE_CAP), DEFAULT_REFERENCE_CAP,
                CFG_REFERENCE_CAP, context);
        DocKind defaultKind = DocKind.fromString(
                stringOf(settings.get(CFG_DEFAULT_DOC_KIND), DEFAULT_DOC_KIND));
        DocStatus defaultStatus = DocStatus.fromString(
                stringOf(settings.get(CFG_DEFAULT_DOC_STATUS), DEFAULT_DOC_STATUS));
        boolean includeArchived = boolOf(settings.get(CFG_INCLUDE_ARCHIVED), DEFAULT_INCLUDE_ARCHIVED);
        boolean includeRejected = boolOf(settings.get(CFG_INCLUDE_REJECTED), DEFAULT_INCLUDE_REJECTED);
        List<DocRule> rules = parseRules(settings.get(CFG_DOCS_RULES));
        return new MarkdownConfig(docsRoots, filePatterns, maxDepth, sectionCap, fileCap, byteCap,
                refCap, defaultKind, defaultStatus, includeArchived, includeRejected, rules);
    }

    /** A simple programmatic config for unit tests (defaults + supplied rules). */
    static MarkdownConfig defaults(List<DocRule> rules, boolean includeArchived, boolean includeRejected) {
        return new MarkdownConfig(DEFAULT_DOCS_ROOTS, DEFAULT_FILE_PATTERNS, DEFAULT_MAX_HEADING_DEPTH,
                DEFAULT_SECTION_BODY_CAP, DEFAULT_FILE_BODY_CAP, DEFAULT_FILE_BYTE_CAP,
                DEFAULT_REFERENCE_CAP, DocKind.UNKNOWN, DocStatus.ACTIVE, includeArchived,
                includeRejected, rules == null ? List.of() : rules);
    }

    /** Full programmatic constructor for unit tests (all knobs). */
    static MarkdownConfig forTests(List<String> docsRoots, List<String> filePatterns, int maxHeadingDepth,
            int sectionBodyCharCap, int fileBodyCharCap, long fileByteCap, int referenceCap,
            DocKind defaultDocKind, DocStatus defaultDocStatus, boolean includeArchived,
            boolean includeRejected, List<DocRule> rules) {
        return new MarkdownConfig(docsRoots, filePatterns, maxHeadingDepth, sectionBodyCharCap,
                fileBodyCharCap, fileByteCap, referenceCap, defaultDocKind, defaultDocStatus,
                includeArchived, includeRejected, rules == null ? List.of() : rules);
    }

    @SuppressWarnings("unchecked")
    private static List<DocRule> parseRules(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<DocRule> rules = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                DocRule rule = parseRule((Map<String, Object>) map);
                if (rule != null) {
                    rules.add(rule);
                }
            }
        }
        return rules;
    }

    private static DocRule parseRule(Map<String, Object> map) {
        Object pattern = map.get("pattern");
        if (pattern == null || pattern.toString().isBlank()) {
            return null;
        }
        AntPathMatcher matcher = new AntPathMatcher(pattern.toString().trim());
        DocKind kind = map.containsKey("docKind") && map.get("docKind") != null
                ? DocKind.fromString(String.valueOf(map.get("docKind"))) : null;
        DocStatus status = map.containsKey("docStatus") && map.get("docStatus") != null
                ? DocStatus.fromString(String.valueOf(map.get("docStatus"))) : null;
        boolean fromFrontmatter = boolOf(map.get("docStatusFromFrontmatter"), false);
        DocStatus statusDefault = map.containsKey("docStatusDefault") && map.get("docStatusDefault") != null
                ? DocStatus.fromString(String.valueOf(map.get("docStatusDefault"))) : null;
        boolean exclude = boolOf(map.get("exclude"), false);
        return new DocRule(pattern.toString().trim(), matcher, kind, status, fromFrontmatter,
                statusDefault, exclude);
    }

    @SuppressWarnings("unchecked")
    private static List<String> stringList(Object value, List<String> fallback) {
        if (value instanceof List<?> list && !list.isEmpty()) {
            return list.stream().map(String::valueOf).toList();
        }
        return fallback;
    }

    private static String stringOf(Object value, String fallback) {
        if (value instanceof String s && !s.isBlank()) {
            return s.trim();
        }
        return fallback;
    }

    private static int intOf(Object value, int fallback, String key, ExtractionContext context) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ex) {
                context.emit(malformedSetting(key, value, fallback));
                return fallback;
            }
        }
        if (value != null) {
            context.emit(malformedSetting(key, value, fallback));
        }
        return fallback;
    }

    private static long longOf(Object value, long fallback, String key, ExtractionContext context) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        if (value instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ex) {
                context.emit(malformedSetting(key, value, fallback));
                return fallback;
            }
        }
        if (value != null) {
            context.emit(malformedSetting(key, value, fallback));
        }
        return fallback;
    }

    private static boolean boolOf(Object value, boolean fallback) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof String s) {
            return Boolean.parseBoolean(s.trim());
        }
        return fallback;
    }

    private static Diagnostic malformedSetting(String key, Object value, Object fallback) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("key", key);
        details.put("value", String.valueOf(value));
        details.put("default", fallback);
        return new Diagnostic(MarkdownDiagnosticCodes.MALFORMED_SETTINGS, DiagnosticSeverity.WARN,
                "pluginSettings.markdown." + key + " is malformed: '" + value + "' is not numeric; "
                        + "using default " + fallback + ".",
                List.of(), "retrieval-profile.yml", List.of(),
                "Set pluginSettings.markdown." + key + " to a number.",
                MarkdownNames.ARTIFACT_GENERATION_ID, MarkdownDiagnosticCodes.PRODUCER, details);
    }

    private static Diagnostic unknownSetting(String key) {
        return new Diagnostic(MarkdownDiagnosticCodes.UNKNOWN_SETTING, DiagnosticSeverity.WARN,
                "Unknown pluginSettings.markdown." + key + " key; ignored.",
                List.of(), "retrieval-profile.yml", List.of(),
                "Remove or correct the key; supported keys: " + KNOWN_SETTINGS,
                MarkdownNames.ARTIFACT_GENERATION_ID, MarkdownDiagnosticCodes.PRODUCER,
                Map.of("key", key));
    }
}
