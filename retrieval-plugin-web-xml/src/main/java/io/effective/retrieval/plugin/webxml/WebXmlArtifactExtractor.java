package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.plugin.sdk.XmlStartTagLines;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.core.api.plugin.sdk.FilePatternSelector;
import io.effective.retrieval.core.api.plugin.sdk.PluginNameWalk;
import io.effective.retrieval.core.api.plugin.sdk.PluginRootResolver;
import io.effective.retrieval.core.api.plugin.sdk.PrunedDirectoryNames;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Feature 150 — extracts {@code web.servlet}/{@code web.filter}/{@code web.listener}/{@code web.mapping}
 * artifacts from {@code web.xml} via a namespace/DTD-agnostic, safe StAX parse (FR-003/FR-004/FR-005).
 *
 * <p>Discovery (FR-002): {@code web.xml} is found by file NAME (a {@link FilePatternSelector}; the default
 * pattern is the bare {@code web.xml}, and a {@code *} does not cross {@code /}) in two walks. The rooted
 * walk reads each root {@link PluginRootResolver} resolves. Feature 477: the project-root walk is the
 * shared {@link PluginNameWalk}, so it follows the same rules as FreeMarker and JavaScript (pruned
 * directories, resolved roots skipped, test-scoped paths and real-path escapes dropped, a symlink to a
 * regular file admitted), and it does not run when a valid {@code pluginSettings.web-xml.roots} fixes the
 * scope.
 *
 * <p>Safe parse (FR-003, constitution): external entity resolution and network DTD/schema loading are
 * disabled; element matching is by LOCAL name (namespace URI ignored), so jakarta/javaee/DTD dialects
 * yield identical artifacts. A DOCTYPE is tolerated (DTD-era documents parse) but external entities are
 * never expanded and no network resource is ever resolved. A per-file size cap bounds the read.
 *
 * <p>Only documents whose ROOT element local-name is {@code web-app} are parsed; {@code web-fragment.xml}
 * is OUT of v1 (FR-004). Duplicate {@code <servlet-name>}/{@code <filter-name>} → first declaration wins +
 * WARN. A mapping with empty/missing {@code <url-pattern>} → NO artifact + WARN. A {@code <jsp-file>}
 * servlet (no {@code <servlet-class>}) → artifact produced, no class field (no link attempt downstream).
 */
final class WebXmlArtifactExtractor {

    static final long MAX_FILE_SIZE_BYTES = 10L * 1024L * 1024L;
    static final String PRODUCER = WebXmlDiagnosticCodes.PRODUCER;
    static final String GENERATION_ID = "artifacts-1";

    static final String KIND_SERVLET = "web.servlet";
    static final String KIND_FILTER = "web.filter";
    static final String KIND_LISTENER = "web.listener";
    static final String KIND_MAPPING = "web.mapping";

    static final String TARGET_KIND_SERVLET = "servlet";
    static final String TARGET_KIND_FILTER = "filter";

    private static final List<String> DEFAULT_ROOTS = List.of(
            "src/main/webapp/WEB-INF", "src/main/webapp", "src/main/resources");
    private static final FilePatternSelector DEFAULT_FILE_PATTERN_SELECTOR =
            FilePatternSelector.defaultOf(List.of("web.xml"));
    // Directory names pruned during the project-root name-walk (build output, VCS, deps, IDE, our own
    // index, competitor index output, agent worktrees). Shared SDK set so the plugin walkers can't drift.

    List<Artifact> extract(Path projectRoot, ProjectProfile profile, Consumer<Diagnostic> sink,
            Predicate<String> accept) {
        return extract(projectRoot, profile, sink, accept, null);
    }

    /**
     * As {@link #extract(Path, ProjectProfile, Consumer, Predicate)}, recording the run's scope in
     * {@code runState} (first call of the run wins) for {@link WebXmlWithdrawals} (feature 477 FR-009).
     */
    List<Artifact> extract(Path projectRoot, ProjectProfile profile, Consumer<Diagnostic> sink,
            Predicate<String> accept, ParseRunState runState) {
        // Configured/default roots (project-relative) PLUS a name-walk from the project root, so a
        // deeply-nested multi-module descriptor (e.g. webapp/src/main/webapp/WEB-INF/web.xml) is discovered by
        // NAME. PluginRootResolver does NOT auto-walk module subdirs, so the project-root walk is what
        // provides multi-module coverage (FR-002).
        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(
                profile, WebXmlRetrievalPlugin.PLUGIN_ID, projectRoot, DEFAULT_ROOTS, sink,
                ProjectProfileRootKinds.WEB_RESOURCE,
                ProjectProfileRootKinds.RESOURCE_MAIN);
        List<Path> roots = scope.includedPaths();
        if (runState != null) {
            runState.computeIfAbsent(WebXmlWalkScope.RUN_SLOT, () -> new WebXmlWalkScope(
                    roots.stream().map(root -> relativize(projectRoot, root)).toList(), scope.fromPluginSettings()));
        }
        FilePatternSelector selector = DEFAULT_FILE_PATTERN_SELECTOR;
        List<Path> files = new ArrayList<>();
        for (Path root : roots) {
            files.addAll(matchingFiles(projectRoot, root, selector, accept));
        }
        // Feature 477 (FR-001, FR-003): the shared helper walks everything outside the resolved roots,
        // unless a valid pluginSettings.web-xml.roots fixed the scope exactly (as for FreeMarker/JavaScript).
        if (!scope.fromPluginSettings()) {
            files.addAll(PluginNameWalk.walk(projectRoot, selector::matches, Set.of(), roots, accept)
                    .acceptedFiles());
        }

        List<Artifact> artifacts = new ArrayList<>();
        // De-dup files: resolved roots can overlap (src/main/webapp contains src/main/webapp/WEB-INF), and a
        // single web.xml must produce exactly one artifact set, never a doubled one. One sort over the union
        // keeps the extraction order a function of the relative path alone (feature 477 FR-004).
        Set<String> seen = new LinkedHashSet<>();
        files.sort(java.util.Comparator.comparing(p -> relativize(projectRoot, p)));
        for (Path file : files) {
            String relative = relativize(projectRoot, file);
            if (!seen.add(relative)) {
                continue;
            }
            artifacts.addAll(extractFile(projectRoot, file, relative, sink));
        }
        return artifacts;
    }

    /** The rooted walk over one resolved root: pruned below the root, regular files only, no test filter. */
    private List<Path> matchingFiles(Path projectRoot, Path root, FilePatternSelector selector,
            Predicate<String> accept) {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        List<Path> files = new ArrayList<>();
        try {
            Files.walkFileTree(root, new java.nio.file.SimpleFileVisitor<Path>() {
                @Override
                public java.nio.file.FileVisitResult preVisitDirectory(Path dir,
                        java.nio.file.attribute.BasicFileAttributes attrs) {
                    if (!dir.equals(root) && PrunedDirectoryNames.isPruned(dir.getFileName().toString())) {
                        return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFile(Path file,
                        java.nio.file.attribute.BasicFileAttributes attrs) {
                    if (attrs.isRegularFile() && selector.matches(file.getFileName().toString())
                            && accept.test(relativize(projectRoot, file))) {
                        files.add(file);
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            return List.of();
        }
        return files;
    }

    /** Visible for unit tests: parse one web.xml's raw bytes. */
    List<Artifact> extractFromContent(String relativePath, byte[] content, Consumer<Diagnostic> sink) {
        WebXmlDocument doc;
        try {
            doc = parse(content, relativePath, sink);
        } catch (XMLStreamException ex) {
            sink.accept(parseFailure(relativePath, ex.getMessage()));
            return List.of();
        } catch (IOException ex) {
            sink.accept(parseFailure(relativePath, ex.getMessage()));
            return List.of();
        }
        if (doc == null) {
            return List.of();
        }
        return buildArtifacts(relativePath, doc, sink);
    }

    private List<Artifact> extractFile(Path projectRoot, Path file, String relativePath, Consumer<Diagnostic> sink) {
        try {
            long size = Files.size(file);
            if (size > MAX_FILE_SIZE_BYTES) {
                sink.accept(fileTooLarge(relativePath, size));
                return List.of();
            }
            byte[] content = Files.readAllBytes(file);
            return extractFromContent(relativePath, content, sink);
        } catch (IOException ex) {
            sink.accept(parseFailure(relativePath, "Failed to read file: " + ex.getMessage()));
            return List.of();
        }
    }

    // ===== safe StAX parse capturing element text =====

    private WebXmlDocument parse(byte[] content, String relativePath, Consumer<Diagnostic> sink)
            throws XMLStreamException, IOException {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        // Safe XML (constitution): never expand external entities, never fetch a network DTD/schema.
        // DTD support stays ON so a DTD-era <!DOCTYPE web-app ...> document parses, but the resolver
        // refuses any external resource — internal entities expand, external/network entities do not.
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, true);
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        factory.setXMLResolver((publicId, systemId, baseURI, namespace) -> {
            // No external resource is ever resolved (no network, no filesystem entity).
            return new ByteArrayInputStream(new byte[0]);
        });

        // Feature 504: the reader knows each start tag's opening '<' line.
        XmlStartTagLines reader = XmlStartTagLines.open(factory, content);
        try {
            return walk(reader, relativePath, sink);
        } finally {
            reader.close();
        }
    }

    private WebXmlDocument walk(XmlStartTagLines reader, String relativePath, Consumer<Diagnostic> sink)
            throws XMLStreamException {
        WebXmlDocument doc = new WebXmlDocument();
        Deque<String> stack = new ArrayDeque<>();
        StringBuilder text = new StringBuilder();
        String rootLocalName = null;
        // The element currently being built (servlet/filter/listener/*-mapping), captured at depth-2.
        ElementBuilder current = null;
        // 1-based start line of the depth-3 child currently open (for per-url-pattern disambiguation).
        int childLine = 0;
        int childOpenLine = 0;

        while (reader.hasNext()) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                String local = reader.getLocalName();
                // Feature 504: `line` (the start tag's last line) keeps seeding ids and diagnostics;
                // `openLine` (its '<') starts the evidence.
                int line = reader.getLocation().getLineNumber();
                int openLine = reader.startLine().orElse(line);
                stack.push(local);
                if (rootLocalName == null) {
                    rootLocalName = local;
                    if (!"web-app".equals(local)) {
                        // web-fragment.xml and any non-web-app root: not parsed in v1.
                        return null;
                    }
                }
                text.setLength(0);
                if (stack.size() == 2) {
                    current = startChild(local, line, openLine);
                } else if (stack.size() == 3) {
                    childLine = line;
                    childOpenLine = openLine;
                }
            } else if (event == XMLStreamConstants.CHARACTERS
                    || event == XMLStreamConstants.CDATA) {
                text.append(reader.getText());
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                String local = reader.getLocalName();
                String value = text.toString().trim();
                text.setLength(0);
                if (current != null && stack.size() == 3) {
                    current.field(local, value, childLine, childOpenLine);
                } else if (current != null && stack.size() == 2) {
                    doc.complete(current);
                    current = null;
                }
                if (!stack.isEmpty()) {
                    stack.pop();
                }
            }
        }
        return doc;
    }

    private ElementBuilder startChild(String local, int line, int openLine) {
        return switch (local) {
            case "servlet" -> new ElementBuilder(KIND_SERVLET, line, openLine);
            case "filter" -> new ElementBuilder(KIND_FILTER, line, openLine);
            case "listener" -> new ElementBuilder(KIND_LISTENER, line, openLine);
            case "servlet-mapping" -> new ElementBuilder("servlet-mapping", line, openLine);
            case "filter-mapping" -> new ElementBuilder("filter-mapping", line, openLine);
            default -> null;
        };
    }

    // ===== artifact construction =====

    private List<Artifact> buildArtifacts(String relativePath, WebXmlDocument doc, Consumer<Diagnostic> sink) {
        List<Artifact> artifacts = new ArrayList<>();
        Set<String> servletNames = new LinkedHashSet<>();
        Set<String> filterNames = new LinkedHashSet<>();

        for (ElementBuilder servlet : doc.servlets) {
            String name = servlet.first("servlet-name");
            if (name == null || name.isBlank()) {
                continue;
            }
            if (!servletNames.add(name)) {
                sink.accept(duplicateName(relativePath, KIND_SERVLET, name, servlet.line));
                continue;
            }
            artifacts.add(servletArtifact(relativePath, name, servlet));
        }
        for (ElementBuilder filter : doc.filters) {
            String name = filter.first("filter-name");
            if (name == null || name.isBlank()) {
                continue;
            }
            if (!filterNames.add(name)) {
                sink.accept(duplicateName(relativePath, KIND_FILTER, name, filter.line));
                continue;
            }
            artifacts.add(filterArtifact(relativePath, name, filter));
        }
        int listenerIndex = 0;
        for (ElementBuilder listener : doc.listeners) {
            artifacts.add(listenerArtifact(relativePath, listener, listenerIndex++));
        }
        for (ElementBuilder mapping : doc.mappings) {
            artifacts.addAll(mappingArtifacts(relativePath, mapping, sink));
        }
        return artifacts;
    }

    private Artifact servletArtifact(String relativePath, String name, ElementBuilder b) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("servletName", name);
        String clazz = b.first("servlet-class");
        if (clazz != null && !clazz.isBlank()) {
            fields.put("servletClass", clazz);
        }
        String jsp = b.first("jsp-file");
        if (jsp != null && !jsp.isBlank()) {
            fields.put("jspFile", jsp);
        }
        String id = KIND_SERVLET + ":" + relativePath + "#" + name;
        String searchable = String.join(" ", id, name, clazz == null ? "" : clazz);
        return artifact(id, KIND_SERVLET, name, name, "Servlet " + name
                + (clazz == null ? "" : " → " + clazz), searchable, relativePath, fields, b.openLine, b.line);
    }

    private Artifact filterArtifact(String relativePath, String name, ElementBuilder b) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("filterName", name);
        String clazz = b.first("filter-class");
        if (clazz != null && !clazz.isBlank()) {
            fields.put("filterClass", clazz);
        }
        String id = KIND_FILTER + ":" + relativePath + "#" + name;
        String searchable = String.join(" ", id, name, clazz == null ? "" : clazz);
        return artifact(id, KIND_FILTER, name, name, "Filter " + name
                + (clazz == null ? "" : " → " + clazz), searchable, relativePath, fields, b.openLine, b.line);
    }

    private Artifact listenerArtifact(String relativePath, ElementBuilder b, int index) {
        String clazz = b.first("listener-class");
        Map<String, Object> fields = new LinkedHashMap<>();
        String name = clazz != null && !clazz.isBlank() ? clazz : "listener-" + index;
        if (clazz != null && !clazz.isBlank()) {
            fields.put("listenerClass", clazz);
        }
        String idSuffix = clazz != null && !clazz.isBlank() ? clazz : String.valueOf(index);
        String id = KIND_LISTENER + ":" + relativePath + "#" + idSuffix;
        String searchable = String.join(" ", id, name);
        return artifact(id, KIND_LISTENER, name, name, "Servlet listener "
                + name, searchable, relativePath, fields, b.openLine, b.line);
    }

    private List<Artifact> mappingArtifacts(String relativePath, ElementBuilder b, Consumer<Diagnostic> sink) {
        boolean isServlet = "servlet-mapping".equals(b.kind);
        String targetKind = isServlet ? TARGET_KIND_SERVLET : TARGET_KIND_FILTER;
        String targetName = b.first(isServlet ? "servlet-name" : "filter-name");
        if (targetName != null) {
            targetName = targetName.trim();
        }
        List<UrlPattern> patterns = b.urlPatterns();
        if (patterns.isEmpty()) {
            sink.accept(emptyUrlPattern(relativePath, targetKind, targetName, b.line));
            return List.of();
        }
        List<Artifact> artifacts = new ArrayList<>();
        for (UrlPattern up : patterns) {
            if (up.value.isBlank()) {
                sink.accept(emptyUrlPattern(relativePath, targetKind, targetName, up.line));
                continue;
            }
            String name = up.value;
            String id = KIND_MAPPING + ":" + relativePath + "#" + targetKind + ":"
                    + (targetName == null ? "" : targetName) + ":" + up.value + ":" + up.line;
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("urlPattern", up.value);
            fields.put("targetName", targetName == null ? "" : targetName);
            fields.put("targetKind", targetKind);
            String searchable = String.join(" ", id, up.value, targetName == null ? "" : targetName, targetKind);
            artifacts.add(artifact(id, KIND_MAPPING, name, targetKind + ":" + targetName + ":" + up.value,
                    targetKind + " mapping " + up.value + " → " + targetName, searchable, relativePath, fields,
                    up.openLine, up.line));
        }
        return artifacts;
    }

    private Artifact artifact(String id, String kind, String name, String qualifiedName, String summary,
            String searchableText, String relativePath, Map<String, Object> fields, int openLine, int line) {
        // Feature 504: a declaration is cited by its whole start tag, from '<' to its last line.
        Evidence evidence;
        if (openLine == line) {
            evidence = new Evidence(PRODUCER, relativePath, line, line, "",
                    "web.xml " + kind + " declaration", Confidence.EXACT, EvidencePrecision.EXACT_LINE);
        } else {
            evidence = new Evidence(PRODUCER, relativePath, openLine, line, "",
                    "web.xml " + kind + " declaration", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
        }
        return new Artifact(id, kind, "root", name, qualifiedName, summary, searchableText, relativePath,
                fields, PRODUCER, GENERATION_ID, List.of(evidence));
    }

    // ===== diagnostics =====

    private Diagnostic parseFailure(String relativePath, String reason) {
        return new Diagnostic(WebXmlDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                "Failed to parse web.xml " + relativePath + ": " + reason,
                List.of(), relativePath, List.of(),
                "Verify the file is well-formed XML and readable; skipping.",
                GENERATION_ID, PRODUCER, Map.of("path", relativePath));
    }

    private Diagnostic fileTooLarge(String relativePath, long observedSize) {
        return new Diagnostic(WebXmlDiagnosticCodes.FILE_TOO_LARGE, DiagnosticSeverity.INFO,
                "Skipped web.xml " + relativePath + ": size " + observedSize + " exceeds cap "
                        + MAX_FILE_SIZE_BYTES,
                List.of(), relativePath, List.of(),
                "Reduce file size or relocate; this file was not parsed.",
                GENERATION_ID, PRODUCER,
                Map.of("path", relativePath, "observedSize", observedSize, "cap", MAX_FILE_SIZE_BYTES));
    }

    private Diagnostic duplicateName(String relativePath, String kind, String name, int line) {
        return new Diagnostic(WebXmlDiagnosticCodes.DUPLICATE_NAME, DiagnosticSeverity.WARN,
                "Duplicate " + kind + " name '" + name + "' in " + relativePath + " (first declaration wins).",
                List.of(), relativePath, List.of(),
                "Rename the duplicate declaration; only the first was indexed.",
                GENERATION_ID, PRODUCER,
                Map.of("path", relativePath, "kind", kind, "name", name, "line", line));
    }

    private Diagnostic emptyUrlPattern(String relativePath, String targetKind, String targetName, int line) {
        return new Diagnostic(WebXmlDiagnosticCodes.EMPTY_URL_PATTERN, DiagnosticSeverity.WARN,
                "Skipped " + targetKind + "-mapping for '" + (targetName == null ? "" : targetName)
                        + "' in " + relativePath + " line " + line + ": empty or missing <url-pattern>.",
                List.of(), relativePath, List.of(),
                "Add a non-empty <url-pattern> to the mapping.",
                GENERATION_ID, PRODUCER,
                Map.of("path", relativePath, "targetKind", targetKind,
                        "targetName", targetName == null ? "" : targetName, "line", line));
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

    // ===== parse model =====

    /** {@code line} is the start tag's last line (the id discriminator); {@code openLine} its '<'. */
    private record UrlPattern(String value, int line, int openLine) {
    }

    /** A mutable element under <web-app> being assembled from its child text. */
    private static final class ElementBuilder {
        final String kind;
        final int line;
        final int openLine;
        final Map<String, List<String>> children = new LinkedHashMap<>();
        final List<UrlPattern> urlPatterns = new ArrayList<>();

        ElementBuilder(String kind, int line, int openLine) {
            this.kind = kind;
            this.line = line;
            this.openLine = openLine;
        }

        void field(String local, String value, int childLine, int childOpenLine) {
            if ("url-pattern".equals(local)) {
                urlPatterns.add(new UrlPattern(value, childLine, childOpenLine));
                return;
            }
            children.computeIfAbsent(local, k -> new ArrayList<>()).add(value);
        }

        String first(String local) {
            List<String> values = children.get(local);
            return values == null || values.isEmpty() ? null : values.get(0);
        }

        List<UrlPattern> urlPatterns() {
            return urlPatterns;
        }
    }

    private static final class WebXmlDocument {
        final List<ElementBuilder> servlets = new ArrayList<>();
        final List<ElementBuilder> filters = new ArrayList<>();
        final List<ElementBuilder> listeners = new ArrayList<>();
        final List<ElementBuilder> mappings = new ArrayList<>();

        void complete(ElementBuilder b) {
            switch (b.kind) {
                case KIND_SERVLET -> servlets.add(b);
                case KIND_FILTER -> filters.add(b);
                case KIND_LISTENER -> listeners.add(b);
                case "servlet-mapping", "filter-mapping" -> mappings.add(b);
                default -> { /* ignore */ }
            }
        }
    }
}
