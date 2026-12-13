package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.plugin.sdk.XmlStartTagLines;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import io.effective.retrieval.core.api.plugin.sdk.FilePatternSelector;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

public class MyBatisStatementExtractor {
    // Feature 100: default filePatterns for mapper file discovery (content sniff still gates via looksLikeMapper).
    private static final FilePatternSelector DEFAULT_FILE_PATTERN_SELECTOR =
            FilePatternSelector.defaultOf(List.of("*.xml"));
    private static final String PLUGIN_ID = "mybatis";

    private static final String STANDARD_MAPPER_DOCTYPE = """
            <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
            """.trim();
    static final Pattern STANDARD_MAPPER_DOCTYPE_PATTERN = Pattern.compile(
            "<!DOCTYPE\\s+mapper\\s+PUBLIC\\s+\"-//mybatis.org//DTD Mapper 3.0//EN\"\\s+"
                    + "\"https?://mybatis\\.org/dtd/mybatis-3-mapper\\.dtd\"\\s*>");
    private static final Pattern XML_WHITESPACE_OR_COMMENT = Pattern.compile("(\\s|<!--.*?-->)*", Pattern.DOTALL);
    private static final Set<String> STATEMENT_ELEMENTS = Set.of("select", "insert", "update", "delete");
    private static final Set<String> DYNAMIC_ELEMENTS = Set.of(
            "if", "choose", "when", "otherwise", "foreach", "trim", "where", "set", "bind");

    private static final java.util.function.Consumer<Diagnostic> NO_OP_SINK = d -> {};

    /**
     * Feature 338: the line a parse-failure diagnostic reports when no line was ever located. It is a
     * whole-file placeholder, not a located line — evidence carrying it declares
     * {@link EvidencePrecision#FILE_LEVEL}.
     */
    private static final int UNLOCATED_LINE = 1;

    public List<Artifact> extract(Path projectRoot) {
        return extract(projectRoot, null, NO_OP_SINK, relativePath -> true);
    }

    public List<Artifact> extract(Path projectRoot, ProjectProfile profile) {
        return extract(projectRoot, profile, NO_OP_SINK, relativePath -> true);
    }

    // Feature 098: file-selection predicate threaded from ExtractionContext.accepts (filter before read).
    public List<Artifact> extract(Path projectRoot, ProjectProfile profile,
            java.util.function.Predicate<String> accept) {
        return extract(projectRoot, profile, NO_OP_SINK, accept);
    }

    // F-4 fix: diagnosticSink threaded so malformed_settings is forwarded to the caller.
    public List<Artifact> extract(Path projectRoot, ProjectProfile profile,
            java.util.function.Consumer<Diagnostic> diagnosticSink,
            java.util.function.Predicate<String> accept) {
        Path resolvedRoot = projectRoot;
        List<Artifact> artifacts = new ArrayList<>();
        for (MapperFile file : mapperFiles(resolvedRoot, profile, accept, diagnosticSink)) {
            // Feature 104 US3: classify non-mapper XML (Hibernate HBM, Liquibase, …) as "not applicable"
            // BEFORE any deep parse — no artifact, no diagnostic.
            if (!looksLikeMapper(file.xml())) {
                continue;
            }
            if (!isWellFormedXml(file.xml())) {
                continue;
            }
            ParsedMapper mapper = parseMapper(file.xml());
            // Feature 065: accumulate file-level aggregates while emitting statements.
            List<String> statementNames = new ArrayList<>();
            java.util.SortedSet<String> tableUnion = new java.util.TreeSet<>();
            java.util.SortedMap<String, Integer> sqlTypeCounts = new java.util.TreeMap<>();
            for (StatementElement statement : mapper.statements()) {
                String kind = statement.kind();
                String statementId = statement.id();
                Evidence evidence = new Evidence("mybatis", file.relativePath(), statement.lineStart(), statement.lineEnd(),
                        snippet(file.xml(), statement.lineStart(), statement.lineEnd()),
                        "MyBatis " + kind + " statement", Confidence.EXACT,
                        EvidencePrecision.EXACT_RANGE);
                Map<String, Object> fields = new LinkedHashMap<>();
                fields.put("sql", statement.sql());
                fields.put("statementKind", kind);
                fields.put("namespace", mapper.namespace());
                fields.put("statementId", statementId);
                if (statement.unsupportedReason() != null) {
                    fields.put("unsupportedReason", statement.unsupportedReason());
                }
                if (statement.includeRefId() != null) {
                    fields.put("includeRefId", statement.includeRefId());
                }
                MyBatisStatementMetadata metadata = MyBatisStatementMetadata.from(kind, statement.sql());
                metadata.writeInto(fields);
                artifacts.add(new Artifact(ArtifactIds.myBatisStatement(mapper.namespace(), statementId),
                        "mybatis.statement", "root", statementId, mapper.namespace() + "." + statementId,
                        "MyBatis statement " + statementId, statement.sql(), file.relativePath(), fields,
                        "mybatis", "artifacts-1", List.of(evidence)));
                statementNames.add(statementId);
                tableUnion.addAll(metadata.tables());
                sqlTypeCounts.merge(metadata.sqlType(), 1, Integer::sum);
            }
            artifacts.add(mapperArtifact(mapper.namespace(), file.relativePath(), statementNames,
                    tableUnion, sqlTypeCounts, mapper.mapperLine(), mapper.mapperTagEndLine()));
        }
        return artifacts;
    }

    /**
     * Feature 065: one aggregate {@code mybatis.mapper} artifact per mapper file. The id is built
     * in-plugin (NOT via core-api {@code ArtifactIds}). Carries the namespace, source path,
     * statement count, statement names (source order), the deduplicated sorted table union, and the
     * per-SQL-verb counts. Never carries raw SQL.
     */
    static Artifact mapperArtifact(String namespace, String sourcePath, List<String> statements,
            java.util.SortedSet<String> tables, java.util.SortedMap<String, Integer> sqlTypeCounts,
            int line, int tagEndLine) {
        String simpleName = simpleName(namespace);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("namespace", namespace);
        fields.put("sourcePath", sourcePath);
        fields.put("statementCount", statements.size());
        fields.put("statements", List.copyOf(statements));
        fields.put("tables", List.copyOf(tables));
        fields.put("sqlTypeCounts", new LinkedHashMap<>(sqlTypeCounts));
        // Feature 504: the mapper declaration is cited by its whole start tag, '<' to its last line.
        Evidence evidence;
        if (line == tagEndLine) {
            evidence = new Evidence("mybatis", sourcePath, line, line, "mapper " + namespace,
                    "MyBatis mapper file", Confidence.EXACT, EvidencePrecision.EXACT_LINE);
        } else {
            evidence = new Evidence("mybatis", sourcePath, line, tagEndLine, "mapper " + namespace,
                    "MyBatis mapper file", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
        }
        return new Artifact("mybatis.mapper:" + namespace, "mybatis.mapper", "root", simpleName, namespace,
                "MyBatis mapper " + namespace + " (" + statements.size() + " statements)",
                namespace + " " + simpleName, sourcePath, fields, "mybatis", "artifacts-1", List.of(evidence));
    }

    private static String simpleName(String namespace) {
        int dot = namespace.lastIndexOf('.');
        return dot < 0 ? namespace : namespace.substring(dot + 1);
    }

    public List<Diagnostic> diagnostics(Path projectRoot) {
        return diagnostics(projectRoot, null, NO_OP_SINK, relativePath -> true);
    }

    public List<Diagnostic> diagnostics(Path projectRoot, ProjectProfile profile) {
        return diagnostics(projectRoot, profile, NO_OP_SINK, relativePath -> true);
    }

    // Feature 098: excluded files produce no parse diagnostics either (filtered before read).
    public List<Diagnostic> diagnostics(Path projectRoot, ProjectProfile profile,
            java.util.function.Predicate<String> accept) {
        return diagnostics(projectRoot, profile, NO_OP_SINK, accept);
    }

    // F-4 fix: diagnosticSink threaded so malformed_settings is forwarded to the caller.
    public List<Diagnostic> diagnostics(Path projectRoot, ProjectProfile profile,
            java.util.function.Consumer<Diagnostic> diagnosticSink,
            java.util.function.Predicate<String> accept) {
        Path resolvedRoot = projectRoot;
        List<Diagnostic> diagnostics = new ArrayList<>();
        for (MapperFile file : mapperFiles(resolvedRoot, profile, accept, diagnosticSink)) {
            // Feature 104 US3: gate BEFORE the unsafe-doctype/parse checks so non-mapper XML produces no
            // mybatis.xml_parse_failure noise; signature-bearing files keep the existing WARN paths.
            if (!looksLikeMapper(file.xml())) {
                continue;
            }
            String unsafeReason = unsafeDoctypeReason(file.xml());
            if (unsafeReason != null) {
                diagnostics.add(parseDiagnostic(file, unsafeReason));
                continue;
            }
            try {
                parseXml(file.xml());
            } catch (SAXParseException ex) {
                // Feature 338: SAX reports -1 when it has no line. The emitted line is unchanged
                // (the old Math.max(1, ...) produced the same 1) — only the regime is now declared.
                int reported = ex.getLineNumber();
                if (reported > 0) {
                    diagnostics.add(parseDiagnosticAtLine(file, "xml_parse_failure", reported));
                } else {
                    diagnostics.add(parseDiagnosticAtFileLevel(file, "xml_parse_failure"));
                }
            } catch (ParserConfigurationException | SAXException | IOException ex) {
                diagnostics.add(parseDiagnostic(file, "xml_parse_failure"));
            }
        }
        return diagnostics;
    }

    private List<MapperFile> mapperFiles(Path root, ProjectProfile profile,
            java.util.function.Predicate<String> accept,
            java.util.function.Consumer<Diagnostic> diagnosticSink) {
        List<Path> resources = resourceRoots(root, profile);
        if (resources.isEmpty()) {
            return List.of();
        }
        // Feature 100: resolve the filePatterns selector from profile (content sniff still gates via looksLikeMapper).
        // F-4 fix: diagnosticSink threaded so malformed_settings is forwarded to caller.
        boolean filePatternsExplicitlyConfigured = isFilePatternsConfigured(profile);
        FilePatternSelector filePatternSelector = resolveFilePatternSelector(profile, diagnosticSink);
        List<MapperFile> mapperFiles = new ArrayList<>();
        int totalMatchingFiles = 0;
        for (Path resourceRoot : resources) {
            mapperFiles.addAll(mapperFiles(root, resourceRoot, filePatternSelector, accept));
            // Zero-match detection walk only when the operator actually configured the knob —
            // never pay an extra per-root walk on the default path.
            if (filePatternsExplicitlyConfigured) {
                totalMatchingFiles += countMatchingFiles(resourceRoot, filePatternSelector);
            }
        }
        // FR-020 (F-1): if filePatterns was EXPLICITLY configured AND matched zero files
        // across all scanned roots, emit ONE bounded aggregate diagnostic.
        if (filePatternsExplicitlyConfigured && !resources.isEmpty() && totalMatchingFiles == 0) {
            List<String> configuredPatterns = configuredFilePatterns(profile);
            diagnosticSink.accept(zeroMatchDiagnostic(configuredPatterns));
        }
        return mapperFiles.stream()
                .sorted(Comparator.comparing(MapperFile::relativePath))
                .toList();
    }

    /** Returns true iff the profile has an explicit {@code filePatterns} entry for this plugin. */
    @SuppressWarnings("unchecked")
    static boolean isFilePatternsConfigured(ProjectProfile profile) {
        if (profile == null) return false;
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) return false;
        Object myBatisSettings = pluginSettings.get(PLUGIN_ID);
        if (!(myBatisSettings instanceof Map<?, ?> m)) return false;
        return ((Map<String, Object>) m).containsKey("filePatterns");
    }

    /** Returns the explicitly configured filePatterns list (for diagnostic detail). */
    @SuppressWarnings("unchecked")
    static List<String> configuredFilePatterns(ProjectProfile profile) {
        if (profile == null) return List.of();
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) return List.of();
        Object myBatisSettings = pluginSettings.get(PLUGIN_ID);
        if (!(myBatisSettings instanceof Map<?, ?> m)) return List.of();
        Object fp = ((Map<String, Object>) m).get("filePatterns");
        if (!(fp instanceof List<?> rawList)) return List.of();
        return rawList.stream().filter(e -> e instanceof String).map(e -> (String) e).toList();
    }

    /** Counts files under root whose filename matches the selector (for zero-match detection). */
    private static int countMatchingFiles(Path root, FilePatternSelector selector) {
        if (!java.nio.file.Files.isDirectory(root)) return 0;
        try (var stream = java.nio.file.Files.walk(root)) {
            return (int) stream.filter(java.nio.file.Files::isRegularFile)
                    .filter(p -> selector.matches(p.getFileName().toString()))
                    .count();
        } catch (IOException ex) {
            return 0;
        }
    }

    /** FR-020 (F-1): one bounded aggregate WARN when configured filePatterns matched zero files. */
    static Diagnostic zeroMatchDiagnostic(List<String> configuredPatterns) {
        java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("key", "pluginSettings." + PLUGIN_ID + ".filePatterns");
        details.put("configuredPatterns", configuredPatterns);
        return new Diagnostic(
                PLUGIN_ID + ".no_roots_match",
                DiagnosticSeverity.WARN,
                "configured filePatterns matched zero files under the resolved roots",
                List.of(), "retrieval-profile.yml", List.of(),
                "Verify that pluginSettings." + PLUGIN_ID
                        + ".filePatterns glob patterns match your actual file names; "
                        + "check the resolved roots are correct.",
                "artifacts-1", "mybatis", details);
    }

    @SuppressWarnings("unchecked")
    static FilePatternSelector resolveFilePatternSelector(ProjectProfile profile,
            java.util.function.Consumer<Diagnostic> diagnosticSink) {
        if (profile == null) return DEFAULT_FILE_PATTERN_SELECTOR;
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) return DEFAULT_FILE_PATTERN_SELECTOR;
        Object myBatisSettings = pluginSettings.get(PLUGIN_ID);
        if (!(myBatisSettings instanceof Map<?, ?> m)) return DEFAULT_FILE_PATTERN_SELECTOR;
        Object fp = ((Map<String, Object>) m).get("filePatterns");
        if (!(fp instanceof List<?> rawList)) return DEFAULT_FILE_PATTERN_SELECTOR;
        List<String> patterns = rawList.stream()
                .filter(e -> e instanceof String)
                .map(e -> (String) e)
                .toList();
        if (patterns.isEmpty()) return DEFAULT_FILE_PATTERN_SELECTOR;
        // F-4 fix: pass diagnosticSink so malformed_settings is forwarded to the caller.
        FilePatternSelector override = FilePatternSelector.of(PLUGIN_ID, patterns, diagnosticSink);
        return override != null ? override : DEFAULT_FILE_PATTERN_SELECTOR;
    }

    static List<Path> resourceRoots(Path root, ProjectProfile profile) {
        List<ProjectProfileRootResolver.ResolvedRoot> configured = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.RESOURCE_MAIN, ProjectProfileRootKinds.RESOURCE_TEST);
        if (configured.isEmpty()) {
            Path resources = root.resolve("src/main/resources").normalize();
            return Files.exists(resources) ? List.of(resources) : List.of();
        }
        Path normalizedRoot = root.toAbsolutePath().normalize();
        return configured.stream()
                .filter(ProjectProfileRootResolver.ResolvedRoot::included)
                .map(resolvedRoot -> root.resolve(resolvedRoot.path()).normalize())
                .filter(path -> path.toAbsolutePath().normalize().startsWith(normalizedRoot))
                .filter(Files::exists)
                .distinct()
                .sorted()
                .toList();
    }

    private List<MapperFile> mapperFiles(Path root, Path resources, FilePatternSelector filePatternSelector,
            java.util.function.Predicate<String> accept) {
        try (var stream = Files.walk(resources)) {
            return stream.filter(path -> filePatternSelector.matches(path.getFileName().toString()))
                    .filter(path -> accept.test(root.relativize(path).toString()))
                    .sorted(Comparator.comparing(Path::toString))
                    .map(path -> read(root, path))
                    .toList();
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private MapperFile read(Path root, Path file) {
        try {
            return new MapperFile(root.relativize(file).toString(), Files.readString(file));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private boolean isWellFormedXml(String xml) {
        if (unsafeDoctypeReason(xml) != null) {
            return false;
        }
        try {
            parseXml(xml);
            return true;
        } catch (ParserConfigurationException | SAXException | IOException ex) {
            return false;
        }
    }

    private void parseXml(String xml) throws ParserConfigurationException, IOException, SAXException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        setFeature(factory, "http://xml.org/sax/features/external-general-entities", false);
        setFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false);
        setFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        setAttribute(factory, XMLConstants.ACCESS_EXTERNAL_DTD, "");
        setAttribute(factory, XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var builder = factory.newDocumentBuilder();
        builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
        builder.setErrorHandler(new ErrorHandler() {
            @Override
            public void warning(SAXParseException exception) throws SAXException {
                throw exception;
            }

            @Override
            public void error(SAXParseException exception) throws SAXException {
                throw exception;
            }

            @Override
            public void fatalError(SAXParseException exception) throws SAXException {
                throw exception;
            }
        });
        builder.parse(new InputSource(new StringReader(xml)));
    }

    private void setFeature(DocumentBuilderFactory factory, String feature, boolean value)
            throws ParserConfigurationException {
        factory.setFeature(feature, value);
    }

    private void setAttribute(DocumentBuilderFactory factory, String attribute, String value) {
        try {
            factory.setAttribute(attribute, value);
        } catch (IllegalArgumentException ignored) {
            // External entity features and the resolver still prevent local/network loading.
        }
    }

    /**
     * Feature 104 US3: cheap mapper-signature pre-check. A file "looks like" a MyBatis mapper iff it
     * carries a MyBatis mapper DOCTYPE (<code>&lt;!DOCTYPE mapper …&gt;</code>) OR its first XML element
     * is a <code>&lt;mapper&gt;</code> root (namespace-insensitive local name). Hibernate HBM
     * (<code>&lt;hibernate-mapping&gt;</code>) and Liquibase (<code>&lt;databaseChangeLog&gt;</code>) XML
     * therefore classify as "not applicable". A bounded string scan — no full parse. Never throws.
     */
    private boolean looksLikeMapper(String xml) {
        if (xml == null) {
            return false;
        }
        int doctype = xml.indexOf("<!DOCTYPE");
        if (doctype >= 0) {
            int declarationEnd = xml.indexOf('>', doctype);
            String declaration = declarationEnd < 0 ? xml.substring(doctype)
                    : xml.substring(doctype, declarationEnd + 1);
            if (declaration.matches("(?s)<!DOCTYPE\\s+mapper\\b.*")) {
                return true;
            }
        }
        return firstElementLocalNameIsMapper(xml);
    }

    /** True iff the first XML start-element (skipping declaration/DOCTYPE/comments) has local name {@code mapper}. */
    private boolean firstElementLocalNameIsMapper(String xml) {
        try {
            XMLStreamReader reader = xmlReader(xml);
            while (reader.hasNext()) {
                if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                    return "mapper".equals(reader.getLocalName());
                }
            }
        } catch (XMLStreamException | RuntimeException ex) {
            // Malformed-before-first-element XML is treated as not-a-mapper (no signature observed); a
            // signature-bearing-but-malformed file is caught by its <mapper> root or mapper DOCTYPE above.
            return false;
        }
        return false;
    }

    private String unsafeDoctypeReason(String xml) {
        int doctype = xml.indexOf("<!DOCTYPE");
        if (doctype < 0) {
            return null;
        }
        int mapper = xml.indexOf("<mapper", doctype);
        int declarationEnd = xml.indexOf(">", doctype);
        if (declarationEnd < 0 || (mapper >= 0 && declarationEnd > mapper)) {
            return "unsafe_doctype";
        }
        String declaration = xml.substring(doctype, declarationEnd + 1).trim();
        String betweenDeclarationAndMapper = mapper < 0 ? "" : xml.substring(declarationEnd + 1, mapper);
        boolean unsafe = declaration.contains("[")
                || declaration.toUpperCase(java.util.Locale.ROOT).contains("<!ENTITY")
                || !STANDARD_MAPPER_DOCTYPE_PATTERN.matcher(declaration).matches()
                || !XML_WHITESPACE_OR_COMMENT.matcher(betweenDeclarationAndMapper).matches();
        return unsafe ? "unsafe_doctype" : null;
    }

    /**
     * Feature 338: this used to be one construction covering two regimes, clamped by
     * {@code Math.max(1, line)}. The two regimes are now two branches with two literal precision
     * members: the DOCTYPE lookup either found the declaration (a real, located line) or it did not
     * (line {@value #UNLOCATED_LINE} is then a whole-file placeholder for a line never found).
     * The emitted line value is unchanged in both regimes.
     */
    private Diagnostic parseDiagnostic(MapperFile file, String reason) {
        int doctype = file.xml().indexOf("<!DOCTYPE");
        if (doctype < 0) {
            return parseDiagnosticAtFileLevel(file, reason);
        }
        return parseDiagnosticAtLine(file, reason, lineOf(file.xml(), doctype));
    }

    /** The failure was localised to a real line of the mapper; that line fully bounds it. */
    private Diagnostic parseDiagnosticAtLine(MapperFile file, String reason, int line) {
        Evidence evidence = new Evidence("mybatis", file.relativePath(), line, line,
                lineText(file.xml(), line), reason, Confidence.INFERRED,
                EvidencePrecision.EXACT_LINE);
        return parseDiagnostic(file, reason, evidence);
    }

    /** No line was ever located; {@value #UNLOCATED_LINE} is a placeholder for the whole file. */
    private Diagnostic parseDiagnosticAtFileLevel(MapperFile file, String reason) {
        Evidence evidence = new Evidence("mybatis", file.relativePath(), UNLOCATED_LINE, UNLOCATED_LINE,
                lineText(file.xml(), UNLOCATED_LINE), reason, Confidence.INFERRED,
                EvidencePrecision.FILE_LEVEL);
        return parseDiagnostic(file, reason, evidence);
    }

    private Diagnostic parseDiagnostic(MapperFile file, String reason, Evidence evidence) {
        return new Diagnostic("mybatis.xml_parse_failure", DiagnosticSeverity.WARN,
                "MyBatis mapper XML could not be parsed safely", List.of(), file.relativePath(),
                List.of(evidence), "Fix malformed XML or remove unsafe external entity declarations",
                "artifacts-1", "mybatis", Map.of("reason", reason,
                "sourcePath", file.relativePath(), "targetEmitted", false));
    }

    private String lineText(String xml, int lineNumber) {
        String[] lines = xml.split("\\R", -1);
        if (lineNumber <= 0 || lineNumber > lines.length) {
            return "";
        }
        return lines[lineNumber - 1].trim();
    }

    private ParsedMapper parseMapper(String xml) {
        Map<String, String> fragments = fragments(xml);
        String namespace = "unknown.Mapper";
        int mapperLine = 1;
        int mapperTagEndLine = 1;
        List<StatementElement> statements = new ArrayList<>();
        try {
            XMLStreamReader reader = xmlReader(xml);
            while (reader.hasNext()) {
                int event = reader.next();
                if (event != XMLStreamConstants.START_ELEMENT) {
                    continue;
                }
                String name = reader.getLocalName();
                if ("mapper".equals(name)) {
                    mapperTagEndLine = Math.max(1, reader.getLocation().getLineNumber());
                    mapperLine = openLine(reader, mapperTagEndLine);
                    String value = attribute(reader, "namespace");
                    if (value != null && !value.isBlank()) {
                        namespace = value;
                    }
                } else if (STATEMENT_ELEMENTS.contains(name)) {
                    String id = attribute(reader, "id");
                    CollectedContent content = collectElement(reader, fragments, true);
                    if (id != null && !id.isBlank()) {
                        statements.add(new StatementElement(name, id, content.lineStart(), content.lineEnd(),
                                normalizeSql(content.sql()), content.unsupportedReason(), content.includeRefId()));
                    }
                }
            }
        } catch (XMLStreamException ex) {
            throw new IllegalStateException(ex);
        }
        return new ParsedMapper(namespace, mapperLine, mapperTagEndLine, statements);
    }

    private Map<String, String> fragments(String xml) {
        Map<String, String> fragments = new LinkedHashMap<>();
        try {
            XMLStreamReader reader = xmlReader(xml);
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT && "sql".equals(reader.getLocalName())) {
                    String id = attribute(reader, "id");
                    CollectedContent content = collectElement(reader, Map.of(), false);
                    if (id != null && !id.isBlank()) {
                        fragments.put(id, normalizeSql(content.sql()));
                    }
                }
            }
        } catch (XMLStreamException ex) {
            throw new IllegalStateException(ex);
        }
        return fragments;
    }

    private CollectedContent collectElement(
            XMLStreamReader reader,
            Map<String, String> fragments,
            boolean resolveIncludes
    ) throws XMLStreamException {
        int depth = 1;
        int lineStart = openLine(reader, Math.max(1, reader.getLocation().getLineNumber()));
        int lineEnd = lineStart;
        StringBuilder sql = new StringBuilder();
        String unsupportedReason = null;
        String includeRefId = null;
        while (reader.hasNext()) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                String name = reader.getLocalName();
                if (resolveIncludes && "include".equals(name)) {
                    String refid = attribute(reader, "refid");
                    includeRefId = includeRefId == null ? refid : includeRefId;
                    String reason = includeReason(refid, fragments);
                    if (reason == null) {
                        sql.append(' ').append(fragments.get(refid)).append(' ');
                    } else if (unsupportedReason == null) {
                        unsupportedReason = reason;
                    }
                } else if (resolveIncludes && DYNAMIC_ELEMENTS.contains(name) && unsupportedReason == null) {
                    unsupportedReason = "unsupported_statement_shape";
                }
                depth++;
            } else if (event == XMLStreamConstants.CHARACTERS
                    || event == XMLStreamConstants.CDATA
                    || event == XMLStreamConstants.SPACE) {
                sql.append(reader.getText());
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                lineEnd = Math.max(lineStart, reader.getLocation().getLineNumber());
                depth--;
                if (depth == 0) {
                    break;
                }
            }
        }
        return new CollectedContent(sql.toString(), lineStart, lineEnd, unsupportedReason, includeRefId);
    }

    private String includeReason(String refid, Map<String, String> fragments) {
        if (refid == null || refid.isBlank()) {
            return "missing_include";
        }
        if (refid.contains("${")) {
            return "dynamic_include";
        }
        if (refid.contains(".")) {
            return "cross_file_include";
        }
        return fragments.containsKey(refid) ? null : "missing_include";
    }

    private String normalizeSql(String sql) {
        return sql.replaceAll("\\s+", " ").trim();
    }

    private XMLStreamReader xmlReader(String xml) throws XMLStreamException {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return XmlStartTagLines.open(factory, xml);
    }

    /** Feature 504: the current start tag's opening '<' line, or {@code tagEnd} when declined. */
    private static int openLine(XMLStreamReader reader, int tagEnd) throws XMLStreamException {
        return reader instanceof XmlStartTagLines located ? located.startLine().orElse(tagEnd) : tagEnd;
    }

    private String attribute(XMLStreamReader reader, String name) {
        for (int index = 0; index < reader.getAttributeCount(); index++) {
            if (name.equals(reader.getAttributeLocalName(index))) {
                return reader.getAttributeValue(index);
            }
        }
        return null;
    }

    private String snippet(String xml, int lineStart, int lineEnd) {
        String[] lines = xml.split("\\R", -1);
        int from = Math.max(0, lineStart - 1);
        int to = Math.min(lines.length, Math.max(lineStart, lineEnd));
        return String.join("\n", java.util.Arrays.copyOfRange(lines, from, to)).trim();
    }

    private String firstLine(String text) {
        int newline = text.indexOf('\n');
        return (newline >= 0 ? text.substring(0, newline) : text).trim();
    }

    private static int lineOf(String text, int offset) {
        int line = 1;
        int limit = Math.min(offset, text.length() - 1);
        for (int index = 0; index <= limit; index++) {
            if (text.charAt(index) == '\n') {
                line++;
            }
        }
        return line;
    }

    private record MapperFile(String relativePath, String xml) {
    }

    private record ParsedMapper(String namespace, int mapperLine, int mapperTagEndLine, List<StatementElement> statements) {
    }

    private record StatementElement(
            String kind,
            String id,
            int lineStart,
            int lineEnd,
            String sql,
            String unsupportedReason,
            String includeRefId
    ) {
    }

    private record CollectedContent(
            String sql,
            int lineStart,
            int lineEnd,
            String unsupportedReason,
            String includeRefId
    ) {
    }
}
