package io.effective.retrieval.plugin.security;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.plugin.sdk.FilePatternSelector;
import io.effective.retrieval.core.api.plugin.sdk.PluginRootResolver;
import io.effective.retrieval.core.api.plugin.sdk.XmlStaxStackParser;
import io.effective.retrieval.core.api.plugin.sdk.XmlStaxVisitor;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

final class SpringSecurityRuleExtractor {

    static final long MAX_FILE_SIZE_BYTES = 10L * 1024L * 1024L;
    private static final List<String> DEFAULT_ROOTS = List.of(
            "src/main/resources", "src/main/webapp/WEB-INF");
    // Feature 100: default filePatterns replaces the previous FILE_PATTERN regex (case-insensitive via D-1).
    private static final FilePatternSelector DEFAULT_FILE_PATTERN_SELECTOR =
            FilePatternSelector.defaultOf(List.of("applicationContext-security*.xml"));

    private static final String PRODUCER = "spring-security";
    private static final String GENERATION_ID = "artifacts-1";
    private static final String MIGRATION_RISK_RULE_KEY = "spring-security.rule.security-rule";
    private static final String MIGRATION_RISK_REASON = "Spring Security migration risk";
    /**
     * The line the migration-risk evidence emits when the rule artifact located none. Kept at the
     * pre-338 value so no served span moves; the FILE_LEVEL member on that branch is what discloses
     * that the number is a placeholder rather than a position.
     */
    private static final int PLACEHOLDER_LINE = 1;

    List<Artifact> extract(Path projectRoot, ProjectProfile profile, Consumer<Diagnostic> sink) {
        return extract(projectRoot, profile, sink, relativePath -> true);
    }

    // Feature 098: file-selection predicate threaded from ExtractionContext.accepts (filter before read).
    List<Artifact> extract(Path projectRoot, ProjectProfile profile, Consumer<Diagnostic> sink,
            Predicate<String> accept) {
        List<Path> roots = PluginRootResolver.resolve(
                profile, SpringSecurityRetrievalPlugin.PLUGIN_ID, projectRoot, DEFAULT_ROOTS, sink,
                ProjectProfileRootKinds.RESOURCE_MAIN,
                ProjectProfileRootKinds.WEB_RESOURCE);

        // Feature 100: resolve the filePatterns selector (user override or default).
        boolean filePatternsExplicitlyConfigured = isFilePatternsConfigured(profile);
        FilePatternSelector filePatternSelector = resolveFilePatternSelector(profile, sink);

        List<Artifact> artifacts = new ArrayList<>();
        int totalFilesScanned = 0;
        for (Path root : roots) {
            artifacts.addAll(extractFromRoot(projectRoot, root, filePatternSelector, sink, accept));
            // Zero-match detection walk only when the operator actually configured the knob —
            // never pay an extra per-root walk on the default path.
            if (filePatternsExplicitlyConfigured) {
                totalFilesScanned += countMatchingFiles(root, filePatternSelector);
            }
        }
        // FR-020 (F-1): if filePatterns was EXPLICITLY configured AND matched zero files
        // across all scanned roots, emit ONE bounded aggregate diagnostic. Do NOT emit
        // when the default pattern matched nothing (normal framework absence, not an operator trap).
        if (filePatternsExplicitlyConfigured && !roots.isEmpty() && totalFilesScanned == 0) {
            List<String> configuredPatterns = configuredFilePatterns(profile);
            sink.accept(zeroMatchDiagnostic(configuredPatterns));
        }
        return artifacts;
    }

    @SuppressWarnings("unchecked")
    private static FilePatternSelector resolveFilePatternSelector(
            ProjectProfile profile, Consumer<Diagnostic> sink) {
        if (profile == null) return DEFAULT_FILE_PATTERN_SELECTOR;
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) return DEFAULT_FILE_PATTERN_SELECTOR;
        Object secSettings = pluginSettings.get(SpringSecurityRetrievalPlugin.PLUGIN_ID);
        if (!(secSettings instanceof Map<?, ?> m)) return DEFAULT_FILE_PATTERN_SELECTOR;
        Object fp = ((Map<String, Object>) m).get("filePatterns");
        if (!(fp instanceof List<?> rawList)) return DEFAULT_FILE_PATTERN_SELECTOR;
        List<String> patterns = rawList.stream()
                .filter(e -> e instanceof String)
                .map(e -> (String) e)
                .toList();
        if (patterns.isEmpty()) return DEFAULT_FILE_PATTERN_SELECTOR;
        FilePatternSelector override = FilePatternSelector.of(
                SpringSecurityRetrievalPlugin.PLUGIN_ID, patterns, sink);
        return override != null ? override : DEFAULT_FILE_PATTERN_SELECTOR;
    }

    /** Returns true iff the profile has an explicit {@code filePatterns} entry for this plugin. */
    @SuppressWarnings("unchecked")
    private static boolean isFilePatternsConfigured(ProjectProfile profile) {
        if (profile == null) return false;
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) return false;
        Object secSettings = pluginSettings.get(SpringSecurityRetrievalPlugin.PLUGIN_ID);
        if (!(secSettings instanceof Map<?, ?> m)) return false;
        return ((Map<String, Object>) m).containsKey("filePatterns");
    }

    /** Returns the explicitly configured filePatterns list (for diagnostic detail). */
    @SuppressWarnings("unchecked")
    private static List<String> configuredFilePatterns(ProjectProfile profile) {
        if (profile == null) return List.of();
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) return List.of();
        Object secSettings = pluginSettings.get(SpringSecurityRetrievalPlugin.PLUGIN_ID);
        if (!(secSettings instanceof Map<?, ?> m)) return List.of();
        Object fp = ((Map<String, Object>) m).get("filePatterns");
        if (!(fp instanceof List<?> rawList)) return List.of();
        return rawList.stream().filter(e -> e instanceof String).map(e -> (String) e).toList();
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
    private static Diagnostic zeroMatchDiagnostic(List<String> configuredPatterns) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("key", "pluginSettings." + SpringSecurityRetrievalPlugin.PLUGIN_ID + ".filePatterns");
        details.put("configuredPatterns", configuredPatterns);
        return new Diagnostic(
                SpringSecurityRetrievalPlugin.PLUGIN_ID + ".no_roots_match",
                DiagnosticSeverity.WARN,
                "configured filePatterns matched zero files under the resolved roots",
                List.of(), "retrieval-profile.yml", List.of(),
                "Verify that pluginSettings." + SpringSecurityRetrievalPlugin.PLUGIN_ID
                        + ".filePatterns glob patterns match your actual file names; "
                        + "check the resolved roots are correct.",
                GENERATION_ID, PRODUCER, details);
    }

    private List<Artifact> extractFromRoot(Path projectRoot, Path root,
            FilePatternSelector filePatternSelector,
            Consumer<Diagnostic> sink, Predicate<String> accept) {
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
        List<Artifact> artifacts = new ArrayList<>();
        for (Path file : files) {
            String relative = relativize(projectRoot, file);
            try {
                long size = Files.size(file);
                if (size > MAX_FILE_SIZE_BYTES) {
                    sink.accept(fileTooLargeDiagnostic(relative, size));
                    continue;
                }
                try (InputStream in = Files.newInputStream(file)) {
                    artifacts.addAll(extractRules(relative, in, sink));
                }
            } catch (XMLStreamException ex) {
                sink.accept(parseFailureDiagnostic(relative,
                        "XML parse error: " + ex.getMessage()));
            } catch (IOException ex) {
                sink.accept(parseFailureDiagnostic(relative,
                        "Failed to read file: " + ex.getMessage()));
            }
        }
        return artifacts;
    }

    private List<Artifact> extractRules(String relativePath, InputStream in, Consumer<Diagnostic> sink)
            throws XMLStreamException {
        List<Artifact> artifacts = new ArrayList<>();
        int[] httpBlockIndex = {-1};
        // Feature 082R(c): the current <http> block's readable profile name, if the schema provides
        // one. Prefer a `name` attribute (named SecurityFilterChain), else the chain `pattern`
        // attribute; null when neither is present (→ synthesized label below). Generic: no project
        // profile name is hardcoded.
        String[] httpProfileAttr = {null};
        XmlStaxStackParser.parse(in, new XmlStaxVisitor() {
            @Override
            public void onElementStart(String path, XMLStreamReader reader, int line) {
                // Feature 504: `line` is the start tag's opening '<' line; the start tag's last
                // line keeps seeding the id and the misplaced diagnostic, exactly as before (FR-006).
                int tagEndLine = reader.getLocation().getLineNumber();
                // Each <http> block opens a fresh logical scope.
                if (path.endsWith("/http")) {
                    httpBlockIndex[0]++;
                    String name = reader.getAttributeValue(null, "name");
                    String chainPattern = reader.getAttributeValue(null, "pattern");
                    httpProfileAttr[0] = name != null && !name.isBlank() ? name
                            : (chainPattern != null && !chainPattern.isBlank() ? chainPattern : null);
                }
                if (!path.endsWith("/intercept-url")) {
                    return;
                }
                String pattern = reader.getAttributeValue(null, "pattern");
                String access = reader.getAttributeValue(null, "access");
                if (pattern == null || pattern.isBlank() || access == null || access.isBlank()) {
                    return;
                }
                if (!path.contains("/http/")) {
                    sink.accept(misplacedDiagnostic(relativePath, path, tagEndLine));
                    return;
                }
                String method = reader.getAttributeValue(null, "method");
                String requiresChannel = reader.getAttributeValue(null, "requires-channel");
                Map<String, Object> fields = new LinkedHashMap<>();
                fields.put("pattern", pattern);
                fields.put("access", access);
                if (method != null && !method.isBlank()) fields.put("method", method);
                if (requiresChannel != null && !requiresChannel.isBlank())
                    fields.put("requiresChannel", requiresChannel);

                int blockIdx = Math.max(0, httpBlockIndex[0]);
                // Feature 077: the (source file, <http>-block index) pair is the profile discriminator
                // when an app defines multiple authentication profiles (e.g. one file/block per
                // profile). Surfaced as structured facts so describe_artifact_structure distinguishes
                // rules from different profiles — generically, without hardcoding any profile names.
                fields.put("httpBlockIndex", blockIdx);
                fields.put("sourceFile", relativePath);
                // Feature 082R(c): a readable, deterministic profile label so an agent can answer
                // "which profile governs this rule?" / "both profiles?" directly. Prefer the <http>
                // name/pattern attribute; otherwise synthesize a stable label from the (file, block)
                // discriminator. Stable across re-index of unchanged input; shifts only if an <http>
                // block is inserted before an existing one (documented limitation, spec FR-008).
                String profileLabel = httpProfileAttr[0] != null
                        ? httpProfileAttr[0]
                        : relativePath + "#http[" + blockIdx + "]";
                fields.put("profileLabel", profileLabel);
                String id = SpringSecurityRetrievalPlugin.RULE_KIND + ":" + relativePath
                        + ":" + blockIdx + ":" + tagEndLine;
                // A single <intercept-url> start tag is the entire rule, so its lines fully bound it
                // (feature 504: from the opening '<' to the tag's last line).
                Evidence evidence;
                if (line == tagEndLine) {
                    evidence = new Evidence(PRODUCER, relativePath, line, line, "",
                            "Spring Security intercept-url rule", Confidence.EXACT, EvidencePrecision.EXACT_LINE);
                } else {
                    evidence = new Evidence(PRODUCER, relativePath, line, tagEndLine, "",
                            "Spring Security intercept-url rule", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
                }
                String qualifiedName = pattern + (method == null ? "" : ":" + method);
                Artifact rule = new Artifact(
                        id, SpringSecurityRetrievalPlugin.RULE_KIND, "root",
                        pattern, qualifiedName,
                        "Spring Security rule for " + pattern,
                        pattern + " access=" + access,
                        relativePath, fields, PRODUCER, GENERATION_ID, List.of(evidence));
                artifacts.add(rule);
            }
        });
        return artifacts;
    }

    static Artifact securityRuleRisk(Artifact rule) {
        String id = ArtifactIds.migrationRisk(MigrationRiskFields.CATEGORY_SECURITY_RULE,
                rule.id(), MIGRATION_RISK_RULE_KEY);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(MigrationRiskFields.CATEGORY, MigrationRiskFields.CATEGORY_SECURITY_RULE);
        fields.put(MigrationRiskFields.SEVERITY, MigrationRiskFields.SEVERITY_MEDIUM);
        fields.put(MigrationRiskFields.TITLE, "Spring Security rule migration risk");
        fields.put(MigrationRiskFields.SOURCE_ARTIFACT_ID, rule.id());
        fields.put(MigrationRiskFields.RULE_KEY, MIGRATION_RISK_RULE_KEY);
        fields.put(MigrationRiskFields.DETAIL,
                "Spring Security authorization rules may require review during migration.");
        // Feature 338: two constructions, selected by whether the RULE artifact actually located a
        // line. When it did, the risk evidence copies the rule's own single-line <intercept-url>
        // position, which fully bounds it. When it did not, the 1 below is the pre-338 placeholder for
        // a position nobody ever found; it is emitted unchanged (no served span moves), but declaring
        // EXACT_LINE over it would assert a locality that was never established.
        Integer ruleLine = locatedEvidenceLine(rule);
        Evidence evidence;
        if (ruleLine != null) {
            evidence = new Evidence(PRODUCER, rule.sourceLocation(), ruleLine, ruleLine, rule.name(),
                    MIGRATION_RISK_REASON, Confidence.EXACT, EvidencePrecision.EXACT_LINE);
        } else {
            evidence = new Evidence(PRODUCER, rule.sourceLocation(), PLACEHOLDER_LINE, PLACEHOLDER_LINE,
                    rule.name(), MIGRATION_RISK_REASON, Confidence.EXACT, EvidencePrecision.FILE_LEVEL);
        }
        return new Artifact(id, MigrationRiskFields.KIND, rule.module(),
                MigrationRiskFields.CATEGORY_SECURITY_RULE,
                rule.id() + ":" + MIGRATION_RISK_RULE_KEY,
                "Migration risk for Spring Security rule " + rule.name(),
                "migration risk Spring Security SECURITY_RULE " + rule.name() + " " + rule.id(),
                rule.sourceLocation(), fields, PRODUCER, GENERATION_ID, List.of(evidence));
    }

    /**
     * Feature 338: returns the line the source artifact actually located, or {@code null} when it
     * located none. The previous shape buried a hardcoded {@code 1} here, so "the parser found line 1"
     * and "nobody ever found a line" reached the call site as the same {@code int} and could not be
     * told apart when declaring a precision. The caller still emits {@link #PLACEHOLDER_LINE} on the
     * unlocated branch, so the served values are unchanged.
     */
    private static Integer locatedEvidenceLine(Artifact artifact) {
        if (artifact.evidence() == null || artifact.evidence().isEmpty()) {
            return null;
        }
        return artifact.evidence().get(0).lineStart();
    }

    private Diagnostic fileTooLargeDiagnostic(String relativePath, long observedSize) {
        return new Diagnostic("spring-security.file_too_large", DiagnosticSeverity.INFO,
                "Skipped security XML " + relativePath + ": size " + observedSize
                        + " exceeds cap " + MAX_FILE_SIZE_BYTES,
                List.of(), relativePath, List.of(),
                "Reduce file size or relocate; this file was not parsed.",
                GENERATION_ID, PRODUCER,
                Map.of("path", relativePath, "observedSize", observedSize, "cap", MAX_FILE_SIZE_BYTES));
    }

    private Diagnostic parseFailureDiagnostic(String relativePath, String reason) {
        return new Diagnostic("spring-security.parse_failure", DiagnosticSeverity.WARN,
                "Failed to parse security XML " + relativePath + ": " + reason,
                List.of(), relativePath, List.of(),
                "Verify the file is well-formed XML and readable; skipping.",
                GENERATION_ID, PRODUCER, Map.of("path", relativePath));
    }

    private Diagnostic misplacedDiagnostic(String relativePath, String path, int line) {
        return new Diagnostic("spring-security.misplaced_intercept_url", DiagnosticSeverity.INFO,
                "Skipped misplaced <intercept-url> at " + relativePath + " line " + line
                        + " (path " + path + " is not inside <http>).",
                List.of(), relativePath, List.of(),
                "Move <intercept-url> inside a <security:http> block.",
                GENERATION_ID, PRODUCER, Map.of("path", relativePath, "elementPath", path, "line", line));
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
}
