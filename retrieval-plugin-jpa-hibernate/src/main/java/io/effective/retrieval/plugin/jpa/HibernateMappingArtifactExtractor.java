package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import io.effective.retrieval.core.api.plugin.sdk.FilePatternSelector;
import io.effective.retrieval.core.api.plugin.sdk.PluginRootResolver;
import io.effective.retrieval.core.api.plugin.sdk.XmlStartTagLines;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

public class HibernateMappingArtifactExtractor {
    private static final String PRODUCER = "jpa-hibernate";
    private static final String DEFAULT_GENERATION = "artifacts-1";
    // Feature 100: default filePatterns for HBM walk (D-2: entity walk stays *.java, not affected).
    private static final FilePatternSelector DEFAULT_HBM_SELECTOR =
            FilePatternSelector.defaultOf(List.of("*.hbm.xml"));
    private static final String PLUGIN_ID = "jpa-hibernate";

    public List<Artifact> extract(Path projectRoot) {
        return extractWithDiagnostics(projectRoot).artifacts();
    }

    /**
     * Feature 122 US1 (FR-007/009/010): the context-wired path. HBM mappings carry no javax/jakarta
     * persistence namespace in v1, so each emitted {@code jpa.entity} resolves to the
     * {@code jpa-unknown} sentinel and the three compact version fields are stamped + the file-scope
     * decision recorded in the injected store (via {@link JpaVersionStamper}).
     */
    public List<Artifact> extract(Path projectRoot, io.effective.retrieval.core.api.plugin.ExtractionContext context) {
        HibernateMappingExtractionResult result = extractWithDiagnostics(projectRoot, context.projectProfile(),
                context.pathAwareAcceptor(projectRoot));
        result.diagnostics().forEach(context::emit);
        return JpaVersionStamper.stamp(result.artifacts(), context);
    }

    public HibernateMappingExtractionResult extractWithDiagnostics(Path projectRoot) {
        Path root = resolveProjectRoot(projectRoot);
        return extractWithDiagnostics(root, new ProjectProfile("hibernate-xml-default", root, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), DEFAULT_GENERATION));
    }

    public HibernateMappingExtractionResult extractWithDiagnostics(Path projectRoot, ProjectProfile profile) {
        return extractWithDiagnostics(projectRoot, profile, relativePath -> true);
    }

    // Feature 098: project-wide file selection (ExtractionContext.accepts) applied before parsing.
    public HibernateMappingExtractionResult extractWithDiagnostics(Path projectRoot, ProjectProfile profile,
            java.util.function.Predicate<String> accept) {
        SourceRootResolution resolution = resolveSourceRoots(projectRoot, profile);
        List<Artifact> artifacts = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>(resolution.diagnostics());
        String generationId = generationId(profile);
        // Feature 100: resolve HBM filePatterns selector from profile (D-2: entity walk not affected).
        boolean filePatternsExplicitlyConfigured = isHbmFilePatternsConfigured(profile);
        FilePatternSelector hbmSelector = resolveHbmFilePatternSelector(profile, diagnostics::add);
        int totalFilesScanned = 0;
        for (SourceRoot sourceRoot : resolution.roots()) {
            // Zero-match detection walk only when the operator actually configured the knob —
            // never pay an extra per-root walk on the default path.
            if (filePatternsExplicitlyConfigured) {
                totalFilesScanned += countMatchingHbmFiles(sourceRoot.path(), hbmSelector);
            }
            for (Path file : hbmFiles(sourceRoot.path(), sourceRoot.projectRoot(), accept, hbmSelector)) {
                parseFile(sourceRoot, file, artifacts, diagnostics, generationId);
            }
        }
        // FR-020 (F-1): if filePatterns was EXPLICITLY configured AND matched zero files
        // across all scanned roots, emit ONE bounded aggregate diagnostic.
        if (filePatternsExplicitlyConfigured && !resolution.roots().isEmpty() && totalFilesScanned == 0) {
            List<String> configuredPatterns = configuredHbmFilePatterns(profile);
            diagnostics.add(hbmZeroMatchDiagnostic(configuredPatterns, generationId));
        }
        return new HibernateMappingExtractionResult(artifacts, diagnostics);
    }

    @SuppressWarnings("unchecked")
    private static FilePatternSelector resolveHbmFilePatternSelector(
            ProjectProfile profile, java.util.function.Consumer<Diagnostic> sink) {
        if (profile == null) return DEFAULT_HBM_SELECTOR;
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) return DEFAULT_HBM_SELECTOR;
        Object jpaSettings = pluginSettings.get(PLUGIN_ID);
        if (!(jpaSettings instanceof Map<?, ?> m)) return DEFAULT_HBM_SELECTOR;
        Object fp = ((Map<String, Object>) m).get("filePatterns");
        if (!(fp instanceof List<?> rawList)) return DEFAULT_HBM_SELECTOR;
        List<String> patterns = rawList.stream()
                .filter(e -> e instanceof String)
                .map(e -> (String) e)
                .toList();
        if (patterns.isEmpty()) return DEFAULT_HBM_SELECTOR;
        FilePatternSelector override = FilePatternSelector.of(PLUGIN_ID, patterns, sink);
        return override != null ? override : DEFAULT_HBM_SELECTOR;
    }

    /** Returns true iff the profile has an explicit {@code filePatterns} entry for the HBM selector. */
    @SuppressWarnings("unchecked")
    private static boolean isHbmFilePatternsConfigured(ProjectProfile profile) {
        if (profile == null) return false;
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) return false;
        Object jpaSettings = pluginSettings.get(PLUGIN_ID);
        if (!(jpaSettings instanceof Map<?, ?> m)) return false;
        return ((Map<String, Object>) m).containsKey("filePatterns");
    }

    /** Returns the explicitly configured filePatterns list (for diagnostic detail). */
    @SuppressWarnings("unchecked")
    private static List<String> configuredHbmFilePatterns(ProjectProfile profile) {
        if (profile == null) return List.of();
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) return List.of();
        Object jpaSettings = pluginSettings.get(PLUGIN_ID);
        if (!(jpaSettings instanceof Map<?, ?> m)) return List.of();
        Object fp = ((Map<String, Object>) m).get("filePatterns");
        if (!(fp instanceof List<?> rawList)) return List.of();
        return rawList.stream().filter(e -> e instanceof String).map(e -> (String) e).toList();
    }

    /** Counts HBM-matching files under root (for zero-match detection). */
    private static int countMatchingHbmFiles(Path root, FilePatternSelector selector) {
        if (!Files.isDirectory(root)) return 0;
        try (var stream = Files.walk(root)) {
            return (int) stream.filter(Files::isRegularFile)
                    .filter(p -> selector.matches(p.getFileName().toString()))
                    .count();
        } catch (IOException ex) {
            return 0;
        }
    }

    /** FR-020 (F-1): one bounded aggregate WARN when configured filePatterns matched zero HBM files. */
    private Diagnostic hbmZeroMatchDiagnostic(List<String> configuredPatterns, String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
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
                generationId, PRODUCER, Map.copyOf(details));
    }

    private void parseFile(SourceRoot sourceRoot, Path file, List<Artifact> artifacts,
            List<Diagnostic> diagnostics, String generationId) {
        XmlStartTagLines reader = null;
        try {
            if (Files.isDirectory(file)) {
                throw new IOException("Path is a directory");
            }
            // Feature 504: one read. The strict UTF-8 check keeps today's read failure for a
            // non-UTF-8 file (it was Files.readAllLines'); the SDK wrapper then gives each start
            // tag's '<' line, replacing the backward line scan.
            byte[] content = readStrictUtf8(file);
            reader = XmlStartTagLines.open(xmlInputFactory(), content);
            ArrayDeque<ElementFrame> stack = new ArrayDeque<>();
            // Feature 124: the mapping-level package qualifies bare entity names (e.g.
            // <hibernate-mapping package="org.openmrs"> + name="Patient" -> org.openmrs.Patient).
            String mappingPackage = null;
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    String localName = reader.getLocalName();
                    if ("hibernate-mapping".equals(localName)) {
                        mappingPackage = attribute(reader, "package");
                    }
                    // Feature 124: <class> and the three inheritance elements each produce a jpa.entity.
                    // A single-table <subclass> has no own table; it inherits the nearest enclosing
                    // entity element's table from the stack (which already holds the parent frame here).
                    ClassElement classElement = isEntityElement(localName)
                            ? classElement(reader, localName, mappingPackage,
                                    "subclass".equals(localName) ? nearestTable(stack) : null,
                                    reader.startLine().orElse(line(reader)))
                            : null;
                    stack.push(new ElementFrame(localName, classElement));
                } else if (event == XMLStreamConstants.END_ELEMENT && !stack.isEmpty()) {
                    ElementFrame frame = stack.pop();
                    if (frame.classElement() != null) {
                        addClass(sourceRoot, file, frame.classElement(), line(reader), artifacts, diagnostics,
                                generationId);
                    }
                }
            }
        } catch (IOException ex) {
            diagnostics.add(diagnostic(JpaExtractionDiagnosticCodes.READ_FAILED, DiagnosticSeverity.WARN,
                    "Hibernate mapping XML file could not be read.", sourceRoot.projectRoot(), file,
                    "Fix file permissions or exclude this Hibernate mapping file.", generationId,
                    operationalDetails(JpaExtractionDiagnosticCodes.READ_FAILED, sourceRoot, file,
                            Map.of("exception", ex.getClass().getName()))));
        } catch (XMLStreamException ex) {
            diagnostics.add(diagnostic(JpaExtractionDiagnosticCodes.PARSE_FAILED, DiagnosticSeverity.WARN,
                    "Hibernate mapping XML file could not be parsed.", sourceRoot.projectRoot(), file,
                    "Fix XML syntax or exclude this Hibernate mapping file.", generationId,
                    operationalDetails(JpaExtractionDiagnosticCodes.PARSE_FAILED, sourceRoot, file,
                            Map.of("message", message(ex)))));
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (XMLStreamException ignored) {
                    // Closing parser resources should not mask extraction diagnostics.
                }
            }
        }
    }

    private void addClass(SourceRoot sourceRoot, Path file, ClassElement classElement, int lineEnd,
            List<Artifact> artifacts, List<Diagnostic> diagnostics, String generationId) {
        boolean isSubclass = "subclass".equals(classElement.kind());
        boolean hasTable = classElement.table() != null && !classElement.table().isBlank();
        List<String> missing = new ArrayList<>();
        if (classElement.name() == null || classElement.name().isBlank()) {
            missing.add("name");
        }
        // Feature 124: <class>/<joined-subclass>/<union-subclass> require their own table; a single-table
        // <subclass> does not (it inherits) — a tableless subclass is still emitted (FR-003).
        if (!isSubclass && !hasTable) {
            missing.add("table");
        }
        if (!missing.isEmpty()) {
            diagnostics.add(missingAttributeDiagnostic(sourceRoot.projectRoot(), file, classElement.kind(), missing,
                    classElement.lineStart(), lineEnd, generationId));
            return;
        }
        String sourcePath = relativize(sourceRoot.projectRoot(), file);
        String qualifiedName = classElement.name();
        if (classElement.nameUnqualified()) {
            // Feature 124: a bare name with no mapping package keeps an unqualified id — flag it.
            diagnostics.add(lineAnchoredDiagnostic(JpaExtractionDiagnosticCodes.ENTITY_NAME_UNQUALIFIED,
                    "Hibernate entity name '" + qualifiedName + "' is unqualified (no class package available); "
                            + "the jpa.entity id cannot be fully qualified.",
                    "Add a package attribute to <hibernate-mapping> or use a fully-qualified name.",
                    sourcePath, classElement.lineStart(), lineEnd, generationId));
        }
        String entityId = ArtifactIds.jpaEntity(qualifiedName);
        Evidence evidence = new Evidence(PRODUCER, sourcePath, classElement.lineStart(), lineEnd, qualifiedName,
                "Hibernate " + classElement.kind() + " mapping", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
        Map<String, Object> fields = new LinkedHashMap<>();
        String searchableText = qualifiedName;
        if (hasTable) {
            DatabaseTableIdentity tableIdentity = DatabaseTableIdentity.qualified(classElement.catalog(),
                    classElement.schema(), classElement.table(), "hibernate.xml");
            fields.put("table", classElement.table());
            fields.put("tableId", ArtifactIds.databaseTable(tableIdentity));
            fields.putAll(tableIdentity.fields());
            searchableText = String.join(" ", qualifiedName, classElement.table(),
                    tableIdentity.id(), tableIdentity.legacyId());
        } else {
            // Feature 124: a single-table subclass with no resolvable enclosing table — emitted without a
            // table (so it is still searchable) and without a maps_to link.
            diagnostics.add(lineAnchoredDiagnostic(JpaExtractionDiagnosticCodes.SUBCLASS_TABLE_UNRESOLVED,
                    "Hibernate <subclass> '" + qualifiedName + "' has no own table and no enclosing element "
                            + "with a resolvable table; emitted without a table mapping.",
                    "Declare the parent class table or convert to a joined/union-subclass with its own table.",
                    sourcePath, classElement.lineStart(), lineEnd, generationId));
        }
        if (classElement.schema() != null && !classElement.schema().isBlank()) {
            fields.put("schema", classElement.schema());
        }
        if (classElement.catalog() != null && !classElement.catalog().isBlank()) {
            fields.put("catalog", classElement.catalog());
        }
        fields.put("xmlSource", "hibernate-hbm");
        // Feature 124 (FR-007): record the inheritance parent as a field (no traversable link in v1).
        if (classElement.extendsFqn() != null && !classElement.extendsFqn().isBlank()) {
            fields.put("extends", classElement.extendsFqn());
        }
        artifacts.add(new Artifact(entityId, "jpa.entity", sourceRoot.module(), simpleName(qualifiedName),
                qualifiedName, "Hibernate entity " + qualifiedName, searchableText,
                sourcePath, fields, PRODUCER,
                generationId, List.of(evidence)));
    }

    private Diagnostic missingAttributeDiagnostic(Path projectRoot, Path file, String element, List<String> missing,
            int lineStart, int lineEnd, String generationId) {
        String sourcePath = relativize(projectRoot, file);
        Evidence evidence = new Evidence(PRODUCER, sourcePath, lineStart, lineEnd,
                JpaExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE,
                "Hibernate " + element + " mapping is missing required attributes.", Confidence.HEURISTIC,
                EvidencePrecision.EXACT_RANGE);
        return new Diagnostic(JpaExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE, DiagnosticSeverity.WARN,
                "Hibernate " + element + " mapping is missing required attributes.", List.of(), sourcePath,
                List.of(evidence), "Add name and table attributes or exclude this incomplete mapping.",
                generationId, PRODUCER, xmlMissingAttributeDetails(sourcePath, element, missing, lineStart, lineEnd));
    }

    // Feature 124: a WARN diagnostic anchored to the element's line range (used for the reduced-precision
    // unqualified-name and subclass-table-unresolved cases).
    private Diagnostic lineAnchoredDiagnostic(String code, String message, String action, String sourcePath,
            int lineStart, int lineEnd, String generationId) {
        Evidence evidence = new Evidence(PRODUCER, sourcePath, lineStart, lineEnd, code, message,
                Confidence.HEURISTIC, EvidencePrecision.EXACT_RANGE);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", sourcePath);
        details.put("lineStart", lineStart);
        details.put("lineEnd", lineEnd);
        return new Diagnostic(code, DiagnosticSeverity.WARN, message, List.of(), sourcePath, List.of(evidence),
                action, generationId, PRODUCER, Map.copyOf(details));
    }

    // Feature 124: the hbm elements that declare a persistent class (each becomes a jpa.entity).
    private boolean isEntityElement(String localName) {
        return "class".equals(localName) || "joined-subclass".equals(localName)
                || "subclass".equals(localName) || "union-subclass".equals(localName);
    }

    private ClassElement classElement(XMLStreamReader reader, String kind, String mappingPackage,
            String inheritedTable, int lineStart) {
        String rawName = attribute(reader, "name");
        String qualifiedName = resolveQualifiedName(rawName, mappingPackage);
        String rawExtends = attribute(reader, "extends");
        String extendsFqn = (rawExtends == null || rawExtends.isBlank())
                ? null : resolveQualifiedName(rawExtends, mappingPackage);
        String ownTable = attribute(reader, "table");
        // class/joined-subclass/union-subclass carry their own table; subclass inherits from the stack.
        String table = (ownTable != null && !ownTable.isBlank()) ? ownTable : inheritedTable;
        return new ClassElement(kind, qualifiedName, table, attribute(reader, "schema"),
                attribute(reader, "catalog"), lineStart, extendsFqn, isUnqualified(rawName, mappingPackage));
    }

    // Feature 124: Hibernate name resolution — a dotted name is already fully-qualified; a bare name is
    // qualified by the mapping package when present; otherwise it stays bare (reduced precision).
    private String resolveQualifiedName(String name, String mappingPackage) {
        if (name == null || name.isBlank() || name.indexOf('.') >= 0) {
            return name;
        }
        if (mappingPackage != null && !mappingPackage.isBlank()) {
            return mappingPackage + "." + name;
        }
        return name;
    }

    private boolean isUnqualified(String name, String mappingPackage) {
        return name != null && !name.isBlank() && name.indexOf('.') < 0
                && (mappingPackage == null || mappingPackage.isBlank());
    }

    // Feature 124: nearest enclosing entity element that carries a resolved table (joined/union/class own a
    // table; a nested subclass inherits transitively). The parent frame is already on the stack here.
    private String nearestTable(ArrayDeque<ElementFrame> stack) {
        for (ElementFrame frame : stack) {
            ClassElement element = frame.classElement();
            if (element != null && element.table() != null && !element.table().isBlank()) {
                return element.table();
            }
        }
        return null;
    }

    private String attribute(XMLStreamReader reader, String localName) {
        for (int i = 0; i < reader.getAttributeCount(); i++) {
            if (localName.equals(reader.getAttributeLocalName(i))) {
                return reader.getAttributeValue(i);
            }
        }
        return null;
    }

    private XMLInputFactory xmlInputFactory() {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        setParserProperty(factory, XMLInputFactory.SUPPORT_DTD, false);
        setParserProperty(factory, XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        setParserProperty(factory, XMLConstants.ACCESS_EXTERNAL_DTD, "");
        setParserProperty(factory, XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory;
    }

    private void setParserProperty(XMLInputFactory factory, String name, Object value) {
        try {
            factory.setProperty(name, value);
        } catch (IllegalArgumentException ignored) {
            // Some JDK/parser combinations do not support every hardening flag.
        }
    }

    private List<Path> hbmFiles(Path root, Path projectRoot, java.util.function.Predicate<String> accept,
            FilePatternSelector hbmSelector) {
        if (!Files.exists(root)) {
            return List.of();
        }
        try (var stream = Files.walk(root)) {
            return stream.filter(path -> hbmSelector.matches(path.getFileName().toString()))
                    .filter(path -> !isGeneratedPath(projectRoot.relativize(path)))
                    .filter(path -> accept.test(projectRoot.relativize(path).toString()))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private SourceRootResolution resolveSourceRoots(Path projectRoot, ProjectProfile profile) {
        Path root = resolveProjectRoot(projectRoot);
        List<SourceRoot> roots = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        PluginRootResolver.ResolvedScope pluginScope = PluginRootResolver.resolveScope(
                profile, "jpa-hibernate", root, List.of(), diagnostics::add);
        if (!pluginScope.roots().isEmpty()) {
            for (PluginRootResolver.ResolvedRoot configuredRoot : pluginScope.roots()) {
                if (configuredRoot.included()) {
                    roots.add(sourceRoot(root, configuredRoot.path(), configuredRoot.relativePath(),
                            ProjectProfileRootKinds.RESOURCE_MAIN.name()));
                }
            }
            return new SourceRootResolution(roots, diagnostics);
        }
        List<ProjectProfileRootResolver.ResolvedRoot> configuredResources = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.RESOURCE_MAIN,
                ProjectProfileRootKinds.RESOURCE_TEST);
        String generationId = generationId(profile);
        if (configuredResources.isEmpty()) {
            Path fallback = root.resolve("src/main/resources").normalize();
            diagnostics.add(diagnostic(JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK, DiagnosticSeverity.WARN,
                    "No Hibernate XML resource roots configured; using src/main/resources fallback.", root, fallback,
                    "Configure projectProfile.sourceRoots.resources to avoid fallback.", generationId,
                    rootDetails(JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK, root, fallback,
                            ProjectProfileRootKinds.RESOURCE_MAIN.name(), "resources")));
            if (Files.exists(fallback)) {
                roots.add(sourceRoot(root, fallback, "src/main/resources",
                        ProjectProfileRootKinds.RESOURCE_MAIN.name()));
            }
            return new SourceRootResolution(roots, diagnostics);
        }
        for (ProjectProfileRootResolver.ResolvedRoot configured : configuredResources) {
            Path sourceRoot = root.resolve(configured.path()).normalize();
            if (!sourceRoot.startsWith(root)) {
                diagnostics.add(diagnostic(JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, DiagnosticSeverity.WARN,
                        "Configured Hibernate XML resource root escapes project root: " + configured.path(),
                        root, sourceRoot, "Use project-relative Hibernate XML resource roots.", generationId,
                        rootDetails(JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, root, sourceRoot,
                                configured.kind().name(), configured.configuredKey())));
                continue;
            }
            if (!Files.exists(sourceRoot)) {
                diagnostics.add(diagnostic(JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, DiagnosticSeverity.WARN,
                        "Configured Hibernate XML resource root does not exist: " + configured.path(), root,
                        sourceRoot, "Remove the missing root or create it.", generationId,
                        rootDetails(JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, root, sourceRoot,
                                configured.kind().name(), configured.configuredKey())));
                continue;
            }
            roots.add(sourceRoot(root, sourceRoot, configured.path(), configured.kind().name()));
        }
        return new SourceRootResolution(roots, diagnostics);
    }

    private SourceRoot sourceRoot(Path projectRoot, Path sourceRoot, String relativePath, String rootKind) {
        String normalized = relativePath.replace('\\', '/');
        int src = normalized.indexOf("/src/");
        String module = "root";
        if (src > 0) {
            int previous = normalized.lastIndexOf('/', src - 1);
            module = normalized.substring(previous + 1, src);
        }
        return new SourceRoot(projectRoot, sourceRoot, module, rootKind);
    }

    private Map<String, Object> rootDetails(String code, Path projectRoot, Path path, String rootKind,
            String configuredKey) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", relativize(projectRoot, path));
        details.put("rootKind", rootKind);
        details.put("configuredKey", configuredKey);
        String legacyCode = legacyCode(code);
        if (legacyCode != null) {
            details.put("legacyCode", legacyCode);
        }
        return Map.copyOf(details);
    }

    private Map<String, Object> operationalDetails(String code, SourceRoot sourceRoot, Path file,
            Map<String, Object> extra) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", relativize(sourceRoot.projectRoot(), file));
        details.put("rootKind", sourceRoot.rootKind());
        String legacyCode = legacyCode(code);
        if (legacyCode != null) {
            details.put("legacyCode", legacyCode);
        }
        details.putAll(extra);
        return Map.copyOf(details);
    }

    private Map<String, Object> xmlMissingAttributeDetails(String sourcePath, String element, List<String> missing,
            int lineStart, int lineEnd) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", sourcePath);
        details.put("element", element);
        details.put("missingAttributes", List.copyOf(missing));
        details.put("lineStart", lineStart);
        details.put("lineEnd", lineEnd);
        details.put("legacyCode", "jpa.xml_missing_required_attribute");
        return Map.copyOf(details);
    }

    private String legacyCode(String code) {
        if (JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK.equals(code)) {
            return "jpa.source_root_fallback";
        }
        if (JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING.equals(code)) {
            return "jpa.source_root_missing";
        }
        if (JpaExtractionDiagnosticCodes.PARSE_FAILED.equals(code)) {
            return "jpa.parse_failed";
        }
        if (JpaExtractionDiagnosticCodes.READ_FAILED.equals(code)) {
            return "jpa.read_failed";
        }
        return null;
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, Path projectRoot, Path path,
            String action, String generationId, Map<String, Object> details) {
        String sourcePath = relativize(projectRoot, path);
        Evidence evidence = new Evidence(PRODUCER, sourcePath, null, null, code, message, Confidence.HEURISTIC,
                EvidencePrecision.FILE_LEVEL);
        return new Diagnostic(code, severity, message, List.of(), sourcePath, List.of(evidence), action,
                generationId, PRODUCER, details);
    }

    private Path resolveProjectRoot(Path projectRoot) {
        if (Files.exists(projectRoot)) {
            return projectRoot.toAbsolutePath().normalize();
        }
        Path parentRelative = Path.of("..").resolve(projectRoot).normalize();
        return Files.exists(parentRelative) ? parentRelative.toAbsolutePath().normalize()
                : projectRoot.toAbsolutePath().normalize();
    }

    private String generationId(ProjectProfile profile) {
        return profile == null || profile.profileHash() == null || profile.profileHash().isBlank()
                ? DEFAULT_GENERATION : profile.profileHash();
    }

    private String relativize(Path root, Path path) {
        Path absoluteRoot = root.toAbsolutePath().normalize();
        Path absolutePath = path.toAbsolutePath().normalize();
        if (absolutePath.startsWith(absoluteRoot)) {
            return absoluteRoot.relativize(absolutePath).toString();
        }
        return path.toString();
    }

    private boolean isGeneratedPath(Path relativePath) {
        for (Path part : relativePath) {
            if ("target".equals(part.toString())) {
                return true;
            }
        }
        return false;
    }

    private int line(XMLStreamReader reader) {
        return Math.max(1, reader.getLocation().getLineNumber());
    }

    /**
     * Reads a mapping file, failing as {@code Files.readAllLines} did before feature 504 on bytes
     * that are not strict UTF-8 ({@code MalformedInputException}, an {@code IOException}).
     */
    private static byte[] readStrictUtf8(Path file) throws IOException {
        byte[] content = Files.readAllBytes(file);
        StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(content));
        return content;
    }

    private String simpleName(String className) {
        int index = className.lastIndexOf('.');
        return index < 0 ? className : className.substring(index + 1);
    }

    private String message(Exception ex) {
        return ex.getMessage() == null ? ex.getClass().getName() : ex.getMessage();
    }

    private record SourceRoot(Path projectRoot, Path path, String module, String rootKind) {
    }

    private record SourceRootResolution(List<SourceRoot> roots, List<Diagnostic> diagnostics) {
    }

    private record ElementFrame(String localName, ClassElement classElement) {
    }

    // Feature 124: `name` holds the FQN-resolved qualified name; `kind` is the hbm element; `extendsFqn`
    // is the FQN-resolved parent (FR-007, field-only); `nameUnqualified` flags the reduced-precision case.
    private record ClassElement(String kind, String name, String table, String schema, String catalog,
            int lineStart, String extendsFqn, boolean nameUnqualified) {
    }
}
