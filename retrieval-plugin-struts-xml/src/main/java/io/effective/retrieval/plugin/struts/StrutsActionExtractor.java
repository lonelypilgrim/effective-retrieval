package io.effective.retrieval.plugin.struts;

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
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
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

final class StrutsActionExtractor {

    static final long MAX_FILE_SIZE_BYTES = 10L * 1024L * 1024L;
    private static final List<String> DEFAULT_ROOTS = List.of(
            "src/main/webapp/WEB-INF", "src/main/resources");
    // Feature 100: default filePatterns replaces the previous FILE_PATTERN regex.
    // Covers struts.xml and struts-*.xml (case-insensitive via FilePatternSelector D-1).
    // The old regex also matched struts-<anything>.xml — this glob is equivalent and
    // slightly simpler (struts-*.xml matches struts-config.xml, struts-admin.xml, etc.).
    private static final FilePatternSelector DEFAULT_FILE_PATTERN_SELECTOR =
            FilePatternSelector.defaultOf(List.of("struts.xml", "struts-*.xml"));

    private static final String PRODUCER = "struts-xml";
    private static final String GENERATION_ID = "artifacts-1";
    private static final String MIGRATION_RISK_RULE_KEY = "struts.action.legacy-framework";

    List<Artifact> extract(Path projectRoot, ProjectProfile profile, Consumer<Diagnostic> sink) {
        return extract(projectRoot, profile, sink, relativePath -> true);
    }

    // Feature 098: the file-selection predicate (project-root-relative acceptance) is supplied by the
    // coordinator via ExtractionContext.accepts; excluded files are filtered before any read/extraction.
    List<Artifact> extract(Path projectRoot, ProjectProfile profile, Consumer<Diagnostic> sink,
            Predicate<String> accept) {
        List<Path> roots = PluginRootResolver.resolve(
                profile, StrutsXmlRetrievalPlugin.PLUGIN_ID, projectRoot, DEFAULT_ROOTS, sink,
                ProjectProfileRootKinds.WEB_RESOURCE,
                ProjectProfileRootKinds.RESOURCE_MAIN);

        // Feature 100: resolve the filePatterns selector (user override or default).
        boolean filePatternsExplicitlyConfigured = isFilePatternsConfigured(profile);
        FilePatternSelector filePatternSelector = resolveFilePatternSelector(profile, sink);

        List<Artifact> artifacts = new ArrayList<>();
        int totalFilesScanned = 0;
        for (Path root : roots) {
            List<Artifact> rootArtifacts = extractFromRoot(projectRoot, root, filePatternSelector, sink, accept);
            artifacts.addAll(rootArtifacts);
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
        Object strutsSettings = pluginSettings.get(StrutsXmlRetrievalPlugin.PLUGIN_ID);
        if (!(strutsSettings instanceof Map<?, ?> m)) return DEFAULT_FILE_PATTERN_SELECTOR;
        Object fp = ((Map<String, Object>) m).get("filePatterns");
        if (!(fp instanceof List<?> rawList)) return DEFAULT_FILE_PATTERN_SELECTOR;
        List<String> patterns = rawList.stream()
                .filter(e -> e instanceof String)
                .map(e -> (String) e)
                .toList();
        if (patterns.isEmpty()) return DEFAULT_FILE_PATTERN_SELECTOR;
        FilePatternSelector override = FilePatternSelector.of(
                StrutsXmlRetrievalPlugin.PLUGIN_ID, patterns, sink);
        return override != null ? override : DEFAULT_FILE_PATTERN_SELECTOR;
    }

    /** Returns true iff the profile has an explicit {@code filePatterns} entry for this plugin. */
    @SuppressWarnings("unchecked")
    private static boolean isFilePatternsConfigured(ProjectProfile profile) {
        if (profile == null) return false;
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) return false;
        Object strutsSettings = pluginSettings.get(StrutsXmlRetrievalPlugin.PLUGIN_ID);
        if (!(strutsSettings instanceof Map<?, ?> m)) return false;
        return ((Map<String, Object>) m).containsKey("filePatterns");
    }

    /** Returns the explicitly configured filePatterns list (for diagnostic detail). */
    @SuppressWarnings("unchecked")
    private static List<String> configuredFilePatterns(ProjectProfile profile) {
        if (profile == null) return List.of();
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) return List.of();
        Object strutsSettings = pluginSettings.get(StrutsXmlRetrievalPlugin.PLUGIN_ID);
        if (!(strutsSettings instanceof Map<?, ?> m)) return List.of();
        Object fp = ((Map<String, Object>) m).get("filePatterns");
        if (!(fp instanceof List<?> rawList)) return List.of();
        return rawList.stream().filter(e -> e instanceof String).map(e -> (String) e).toList();
    }

    /** Counts files under root whose filename matches the selector (for zero-match detection). */
    private static int countMatchingFiles(Path root, FilePatternSelector selector) {
        if (!java.nio.file.Files.isDirectory(root)) return 0;
        try (java.util.stream.Stream<Path> stream = java.nio.file.Files.walk(root)) {
            return (int) stream.filter(java.nio.file.Files::isRegularFile)
                    .filter(p -> selector.matches(p.getFileName().toString()))
                    .count();
        } catch (java.io.IOException ex) {
            return 0;
        }
    }

    /** FR-020 (F-1): one bounded aggregate diagnostic when configured filePatterns matched zero files. */
    private static Diagnostic zeroMatchDiagnostic(List<String> configuredPatterns) {
        java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("key", "pluginSettings." + StrutsXmlRetrievalPlugin.PLUGIN_ID + ".filePatterns");
        details.put("configuredPatterns", configuredPatterns);
        return new Diagnostic(
                StrutsXmlRetrievalPlugin.PLUGIN_ID + ".no_roots_match",
                DiagnosticSeverity.WARN,
                "configured filePatterns matched zero files under the resolved roots",
                List.of(), "retrieval-profile.yml", List.of(),
                "Verify that pluginSettings." + StrutsXmlRetrievalPlugin.PLUGIN_ID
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
                byte[] content = Files.readAllBytes(file);
                artifacts.addAll(extractActions(relative, content, sink));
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

    private List<Artifact> extractActions(String relativePath, byte[] content, Consumer<Diagnostic> sink)
            throws XMLStreamException {
        List<ActionBuilder> completed = new ArrayList<>();
        java.util.Deque<ActionBuilder> stack = new java.util.ArrayDeque<>();
        // Track the document's root element name to route Struts 1.x vs 2.x extraction.
        // Edge case: a document with no elements (only comments/PIs) leaves rootElement[0]
        // null and produces 0 artifacts with no diagnostic — intentional, mirrors empty-file
        // behavior. The struts-xml.parse_failure path catches actual malformed XML.
        String[] rootElement = {null};
        try (InputStream in = new ByteArrayInputStream(content)) {
            XmlStaxStackParser.parse(in, new XmlStaxVisitor() {
                @Override
                public void onElementStart(String path, XMLStreamReader reader, int line) {
                    if (rootElement[0] == null) {
                        // First element opened — capture root name (path is "/<root>").
                        rootElement[0] = path.startsWith("/") ? path.substring(1) : path;
                    }
                    if (path.endsWith("/action")) {
                        handleActionStart(path, reader, line);
                    } else if (path.endsWith("/forward") && !stack.isEmpty()
                            && "struts-config".equals(rootElement[0])) {
                        handleStruts1Forward(reader, line);
                    } else if (path.endsWith("/result") && !stack.isEmpty()
                            && "struts".equals(rootElement[0])) {
                        handleStruts2ResultStart(reader, line);
                    }
                }

                @Override
                public void onElementEnd(String path, int line) {
                    if (path.endsWith("/action") && !stack.isEmpty()) {
                        completed.add(stack.pop());
                    }
                }

                private void handleActionStart(String path, XMLStreamReader reader, int openLine) {
                    // Feature 504: openLine is the start tag's '<' line (evidence); the start tag's
                    // last line keeps seeding the id and every diagnostic, as before (FR-006).
                    int line = reader.getLocation().getLineNumber();
                    String root = rootElement[0];
                    if ("struts-config".equals(root)) {
                        // Struts 1.x parsing.
                        if (!path.contains("/action-mappings/")) {
                            sink.accept(misplacedActionDiagnostic(relativePath, path, line));
                            return;
                        }
                        String actionPath = reader.getAttributeValue(null, "path");
                        String type = reader.getAttributeValue(null, "type");
                        if (actionPath == null || actionPath.isBlank()
                                || type == null || type.isBlank()) {
                            return;
                        }
                        ActionBuilder b = new ActionBuilder();
                        b.relativePath = relativePath;
                        b.actionPath = actionPath;
                        b.type = type;
                        b.name = reader.getAttributeValue(null, "name");
                        b.input = reader.getAttributeValue(null, "input");
                        b.scope = reader.getAttributeValue(null, "scope");
                        b.line = line;
                        b.openLine = openLine;
                        stack.push(b);
                    } else if ("struts".equals(root)) {
                        // Struts 2.x parsing.
                        if (!path.contains("/package/")) {
                            sink.accept(unsupportedFormatDiagnostic(relativePath,
                                    "Struts 2.x <action> at " + path
                                            + " is not nested inside a <package> element.",
                                    line));
                            return;
                        }
                        String name = reader.getAttributeValue(null, "name");
                        String clazz = reader.getAttributeValue(null, "class");
                        if (name == null || name.isBlank() || clazz == null || clazz.isBlank()) {
                            sink.accept(struts2MissingRequiredAttrsDiagnostic(
                                    relativePath, line, name, clazz));
                            return;
                        }
                        ActionBuilder b = new ActionBuilder();
                        b.relativePath = relativePath;
                        // Map Struts 2.x name -> existing `path` slot for schema compatibility
                        // with downstream link extractors (StrutsTemplateLinkExtractor reads
                        // forwards[].path and the action's path field).
                        b.actionPath = name;
                        b.type = clazz;
                        b.name = name;
                        b.method = reader.getAttributeValue(null, "method");
                        b.line = line;
                        b.openLine = openLine;
                        stack.push(b);
                    } else {
                        sink.accept(unsupportedFormatDiagnostic(relativePath,
                                "Unrecognized root element <" + root
                                        + ">; expected <struts-config> (Struts 1.x) or <struts> (Struts 2.x).",
                                line));
                    }
                }

                private void handleStruts1Forward(XMLStreamReader reader, int line) {
                    String fwdName = reader.getAttributeValue(null, "name");
                    String fwdPath = reader.getAttributeValue(null, "path");
                    if (fwdPath == null || fwdPath.isBlank()) {
                        return;
                    }
                    Map<String, Object> fwd = new LinkedHashMap<>();
                    if (fwdName != null && !fwdName.isBlank()) {
                        fwd.put("name", fwdName);
                    }
                    fwd.put("path", fwdPath);
                    fwd.put("line", line);
                    stack.peek().forwards.add(fwd);
                }

                private void handleStruts2ResultStart(XMLStreamReader reader, int line) {
                    // Register the result with its attributes; text content is
                    // resolved in a post-scan once the document is fully parsed
                    // (the XmlStaxVisitor SDK does not surface element text —
                    // see Evidence.java guidance + XmlStaxVisitor WARNING).
                    String resultName = reader.getAttributeValue(null, "name");
                    String resultType = reader.getAttributeValue(null, "type");
                    stack.peek().pendingResults.add(
                            new PendingResult(line, reader.getLocation().getLineNumber(), resultName, resultType));
                }
            });
        } catch (IOException ex) {
            // ByteArrayInputStream does not throw on close; this is defensive.
            sink.accept(parseFailureDiagnostic(relativePath,
                    "I/O error during parse: " + ex.getMessage()));
            return List.of();
        }
        // Post-scan: resolve Struts 2.x result text content.
        if ("struts".equals(rootElement[0])) {
            enrichStruts2Results(content, completed);
        }
        List<Artifact> artifacts = new ArrayList<>(completed.size());
        for (ActionBuilder b : completed) {
            artifacts.add(b.build());
        }
        return artifacts;
    }

    static Artifact legacyFrameworkRisk(Artifact action) {
        String id = ArtifactIds.migrationRisk(MigrationRiskFields.CATEGORY_LEGACY_FRAMEWORK,
                action.id(), MIGRATION_RISK_RULE_KEY);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(MigrationRiskFields.CATEGORY, MigrationRiskFields.CATEGORY_LEGACY_FRAMEWORK);
        fields.put(MigrationRiskFields.SEVERITY, MigrationRiskFields.SEVERITY_MEDIUM);
        fields.put(MigrationRiskFields.TITLE, "Struts action migration risk");
        fields.put(MigrationRiskFields.SOURCE_ARTIFACT_ID, action.id());
        fields.put(MigrationRiskFields.RULE_KEY, MIGRATION_RISK_RULE_KEY);
        fields.put(MigrationRiskFields.DETAIL,
                "Struts action mappings are legacy framework facts that may require change during migration.");
        Evidence evidence = new Evidence(PRODUCER, action.sourceLocation(), firstEvidenceLine(action),
                firstEvidenceLine(action), action.name(), "Struts action migration risk", Confidence.EXACT,
                EvidencePrecision.EXACT_LINE);
        return new Artifact(id, MigrationRiskFields.KIND, action.module(),
                MigrationRiskFields.CATEGORY_LEGACY_FRAMEWORK,
                action.id() + ":" + MIGRATION_RISK_RULE_KEY,
                "Migration risk for Struts action " + action.name(),
                "migration risk Struts LEGACY_FRAMEWORK " + action.name() + " " + action.id(),
                action.sourceLocation(), fields, PRODUCER, GENERATION_ID, List.of(evidence));
    }

    private static int firstEvidenceLine(Artifact artifact) {
        if (artifact.evidence() == null || artifact.evidence().isEmpty()) {
            return 1;
        }
        Integer line = artifact.evidence().get(0).lineStart();
        return line == null ? 1 : line;
    }

    private static void enrichStruts2Results(byte[] content, List<ActionBuilder> actions) {
        String fileText = new String(content, StandardCharsets.UTF_8);
        String[] lines = fileText.split("\n", -1);
        for (ActionBuilder action : actions) {
            for (PendingResult pr : action.pendingResults) {
                // The inline text is read from the start tag's last line, as before feature 504.
                if (pr.tagEndLine < 1 || pr.tagEndLine - 1 >= lines.length) {
                    continue;
                }
                String text = extractInlineResultText(lines[pr.tagEndLine - 1]);
                if (text == null || text.isEmpty()) {
                    continue;
                }
                Map<String, Object> fwd = new LinkedHashMap<>();
                if (pr.name != null && !pr.name.isBlank()) {
                    fwd.put("name", pr.name);
                }
                if (pr.type != null && !pr.type.isBlank()) {
                    fwd.put("type", pr.type);
                }
                fwd.put("path", text);
                fwd.put("line", pr.line);
                action.forwards.add(fwd);
            }
        }
    }

    private static String extractInlineResultText(String line) {
        // Single-line text-content extraction only. Out of Task 1b scope:
        // (a) multi-line result text (open tag and close tag on different lines);
        // (b) parameterized results (<result><param.../></result>) — their target
        //     lives in a <param name="location"> child we do not parse;
        // (c) CDATA sections inside <result>;
        // (d) CR-only or CR/LF line endings differing from StAX's logical line
        //     number — trim() handles trailing \r so output is safe, but if a
        //     fileText.split("\n") row maps to a different physical row than
        //     pr.line, the lookup silently returns null. All failure modes
        //     produce no forward entry (silent skip), never corrupt data.
        int resultIdx = line.indexOf("<result");
        if (resultIdx < 0) {
            return null;
        }
        int openEnd = line.indexOf('>', resultIdx);
        if (openEnd < 0) {
            return null;
        }
        int closeStart = line.indexOf("</result>", openEnd);
        if (closeStart < 0) {
            return null;
        }
        String inner = line.substring(openEnd + 1, closeStart).trim();
        if (inner.isEmpty() || inner.contains("<")) {
            return null;
        }
        return inner;
    }

    private Diagnostic fileTooLargeDiagnostic(String relativePath, long observedSize) {
        return new Diagnostic("struts-xml.file_too_large", DiagnosticSeverity.INFO,
                "Skipped Struts XML " + relativePath + ": size " + observedSize
                        + " exceeds cap " + MAX_FILE_SIZE_BYTES,
                List.of(), relativePath, List.of(),
                "Reduce file size or relocate; this file was not parsed.",
                GENERATION_ID, PRODUCER,
                Map.of("path", relativePath, "observedSize", observedSize, "cap", MAX_FILE_SIZE_BYTES));
    }

    private Diagnostic parseFailureDiagnostic(String relativePath, String reason) {
        return new Diagnostic("struts-xml.parse_failure", DiagnosticSeverity.WARN,
                "Failed to parse Struts XML " + relativePath + ": " + reason,
                List.of(), relativePath, List.of(),
                "Verify the file is well-formed XML and readable; skipping.",
                GENERATION_ID, PRODUCER, Map.of("path", relativePath));
    }

    private Diagnostic misplacedActionDiagnostic(String relativePath, String path, int line) {
        return new Diagnostic("struts-xml.misplaced_action", DiagnosticSeverity.INFO,
                "Skipped misplaced <action> at " + relativePath + " line " + line
                        + " (path " + path + " is not inside <action-mappings>).",
                List.of(), relativePath, List.of(),
                "Move <action> inside an <action-mappings> block.",
                GENERATION_ID, PRODUCER, Map.of("path", relativePath, "elementPath", path, "line", line));
    }

    private Diagnostic unsupportedFormatDiagnostic(String relativePath, String detail, int line) {
        return new Diagnostic("struts-xml.unsupported_format", DiagnosticSeverity.INFO,
                "Skipped Struts XML element at " + relativePath + " line " + line + ": " + detail,
                List.of(), relativePath, List.of(),
                "Use either Struts 1.x (<struts-config>/<action-mappings>/<action path type>) "
                        + "or Struts 2.x (<struts>/<package>/<action name class>) layout.",
                GENERATION_ID, PRODUCER,
                Map.of("path", relativePath, "line", line, "detail", detail));
    }

    private Diagnostic struts2MissingRequiredAttrsDiagnostic(
            String relativePath, int line, String observedName, String observedClass) {
        return new Diagnostic("struts-xml.struts2_action_missing_required_attrs",
                DiagnosticSeverity.WARN,
                "Skipped Struts 2.x <action> at " + relativePath + " line " + line
                        + ": both `name` and `class` attributes are required (got name="
                        + (observedName == null ? "<missing>" : "\"" + observedName + "\"")
                        + ", class="
                        + (observedClass == null ? "<missing>" : "\"" + observedClass + "\"") + ").",
                List.of(), relativePath, List.of(),
                "Add the missing `name` and/or `class` attribute to the <action> element.",
                GENERATION_ID, PRODUCER,
                Map.of("path", relativePath, "line", line,
                        "observedName", observedName == null ? "" : observedName,
                        "observedClass", observedClass == null ? "" : observedClass));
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

    private static final class ActionBuilder {
        String relativePath;
        String actionPath;
        String type;
        String name;
        String input;
        String scope;
        String method;
        /** The start tag's last line: the id discriminator (unchanged by feature 504). */
        int line;
        /** The start tag's opening '<' line (feature 504). */
        int openLine;
        List<Map<String, Object>> forwards = new ArrayList<>();
        List<PendingResult> pendingResults = new ArrayList<>();

        Artifact build() {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("path", actionPath);
            fields.put("type", type);
            if (name != null && !name.isBlank()) fields.put("name", name);
            if (input != null && !input.isBlank()) fields.put("input", input);
            if (scope != null && !scope.isBlank()) fields.put("scope", scope);
            if (method != null && !method.isBlank()) fields.put("method", method);
            fields.put("forwards", forwards);
            String id = StrutsXmlRetrievalPlugin.ACTION_KIND + ":" + relativePath + ":" + line;
            // Feature 504: the evidence covers the whole start tag, from '<' to its last line.
            Evidence evidence;
            if (openLine == line) {
                evidence = new Evidence(PRODUCER, relativePath, line, line, "",
                        "Struts <action> mapping", Confidence.EXACT, EvidencePrecision.EXACT_LINE);
            } else {
                evidence = new Evidence(PRODUCER, relativePath, openLine, line, "",
                        "Struts <action> mapping", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
            }
            String qualifiedName = actionPath + ":" + type;
            return new Artifact(
                    id, StrutsXmlRetrievalPlugin.ACTION_KIND, "root",
                    actionPath, qualifiedName,
                    "Struts action " + actionPath,
                    actionPath + " type=" + type,
                    relativePath, fields, PRODUCER, GENERATION_ID, List.of(evidence));
        }
    }

    private record PendingResult(int line, int tagEndLine, String name, String type) {}
}
