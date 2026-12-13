package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.plugin.sdk.XmlStartTagLines;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import static io.effective.retrieval.plugin.mybatis.MyBatisAnalysis.*;

final class MyBatisXmlInputs {
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_DEPTH = 64;
    private static final String KEY_NESTING_LIMIT = "#key_nesting_limit";
    private static final String FORMAT_CODE = "mybatis.xml_parse_failure";
    private static final Set<String> MAPPED = Set.of("select", "insert", "update", "delete");
    private static final Set<String> SCRIPT_HANDLERS =
            Set.of("trim", "where", "set", "foreach", "if", "choose", "when", "otherwise", "bind");
    private static final String XML_LANGUAGE_DRIVER = "org.apache.ibatis.scripting.xmltags.XMLLanguageDriver";

    private MyBatisXmlInputs() {
    }

    static Inputs read(Path projectRoot, ExtractionContext context) {
        Path root = projectRoot.toAbsolutePath().normalize();
        context.budgetDiagnostics(FORMAT_CODE, 8);
        var selector = MyBatisStatementExtractor.resolveFilePatternSelector(context.projectProfile(), context::emit);
        var roots = MyBatisStatementExtractor.resourceRoots(root, context.projectProfile());
        var files = new TreeSet<Path>();
        var declarations = new ArrayList<Declaration>();
        var fragments = new ArrayList<Fragment>();
        var mappers = new ArrayList<Mapper>();
        try {
            Path realRoot = root.toRealPath();
            for (Path resource : roots) {
                if (!resource.toRealPath().startsWith(realRoot)) {
                    context.accepts(root, resource);
                    continue;
                }
                try (var walk = Files.walk(resource)) {
                    var paths = walk.iterator();
                    while (paths.hasNext()) {
                        Path file = paths.next();
                        if (file.getFileName() != null && selector.matches(file.getFileName().toString())
                                && (Files.isSymbolicLink(file)
                                || Files.readAttributes(file, BasicFileAttributes.class).isRegularFile())) {
                            files.add(file);
                        }
                    }
                }
            }
            if (files.isEmpty() && !roots.isEmpty()
                    && MyBatisStatementExtractor.isFilePatternsConfigured(context.projectProfile())) {
                context.emit(MyBatisStatementExtractor.zeroMatchDiagnostic(
                        MyBatisStatementExtractor.configuredFilePatterns(context.projectProfile())));
            }
            XMLInputFactory factory = factory();
            for (Path file : files) {
                if (context.accepts(root, file)) {
                    String path = root.relativize(file).toString().replace('\\', '/');
                    Path admitted = file.toRealPath();
                    if (!admitted.startsWith(realRoot)) {
                        context.accepts(root, file);
                        continue;
                    }
                    Node mapper = readMapper(factory, admitted, path, context);
                    if (mapper != null) collect(mapper, declarations, fragments, mappers);
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot read MyBatis XML inputs", ex);
        } catch (UncheckedIOException ex) {
            throw new IllegalStateException("Cannot enumerate MyBatis XML inputs", ex.getCause());
        }
        return new Inputs(declarations, fragments, mappers);
    }

    private static Node readMapper(XMLInputFactory factory, Path file, String path, ExtractionContext context)
            throws IOException {
        BasicFileAttributes before = Files.readAttributes(file, BasicFileAttributes.class);
        if (!before.isRegularFile()) return null;
        if (before.size() > MAX_BYTES) {
            format(context, path, "xml_input_limit", -1);
            return null;
        }
        byte[] bytes;
        try (var input = Files.newInputStream(file)) {
            bytes = input.readNBytes(MAX_BYTES + 1);
        }
        BasicFileAttributes after = Files.readAttributes(file, BasicFileAttributes.class);
        if (bytes.length != before.size() || after.size() != before.size()
                || !after.lastModifiedTime().equals(before.lastModifiedTime())
                || !java.util.Objects.equals(after.fileKey(), before.fileKey())) {
            throw new IOException("MyBatis XML input changed during read");
        }
        try {
            // Feature 504: the reader knows each start tag's opening '<' line.
            XMLStreamReader reader = XmlStartTagLines.open(factory, bytes);
            try {
                int unsafeDoctypeLine = -1;
                while (reader.hasNext()) {
                    int event = reader.next();
                    if (event == XMLStreamConstants.DTD
                            && !MyBatisStatementExtractor.STANDARD_MAPPER_DOCTYPE_PATTERN
                            .matcher(reader.getText().strip()).matches()) {
                        unsafeDoctypeLine = reader.getLocation().getLineNumber();
                    }
                    if (event == XMLStreamConstants.START_ELEMENT) {
                        if (!reader.getLocalName().equals("mapper")) return null;
                        if (unsafeDoctypeLine >= 0) {
                            format(context, path, "unsafe_doctype", unsafeDoctypeLine);
                            return null;
                        }
                        Node mapper = readNode(reader, path, null, 1, false);
                        while (reader.hasNext()) reader.next();
                        return mapper;
                    }
                }
                format(context, path, "xml_parse_failure", -1);
            } finally {
                reader.close();
            }
        } catch (XMLStreamException ex) {
            int line = ex.getLocation() == null ? -1 : ex.getLocation().getLineNumber();
            format(context, path, "xml_parse_failure", line);
        }
        return null;
    }

    record AnnotationScript(Node raw, Node normalized) {}

    static Node script(String sql, Origin origin) {
        AnnotationScript parsed = annotationScript(sql, origin);
        return parsed == null ? null : parsed.normalized();
    }

    static AnnotationScript annotationScript(String sql, Origin origin) {
        if (sql.length() > MAX_BYTES) return null;
        try {
            XMLInputFactory factory = factory();
            // MyBatis' annotation DOM compares qualified names and accepts unbound prefixes.
            factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, false);
            XMLStreamReader reader = factory.createXMLStreamReader(new StringReader(sql));
            try {
                while (reader.hasNext()) {
                    int event = reader.next();
                    if (event == XMLStreamConstants.DTD) return null;
                    if (event == XMLStreamConstants.START_ELEMENT) {
                        if (!reader.getLocalName().equals("script")) return null;
                        Node raw = readNode(reader, origin.path(), origin, 1, false);
                        while (reader.hasNext()) reader.next();
                        return new AnnotationScript(raw, annotationNode(raw, "script"));
                    }
                }
            } finally {
                reader.close();
            }
        } catch (XMLStreamException ex) {
            return null;
        }
        return null;
    }

    private static Node annotationNode(Node node, String tag) {
        if ("#text".equals(tag)) return node;
        if ("bind".equals(tag)) {
            // BindHandler consumes attributes only. A missing expression is a runtime uncertainty.
            String handler = node.attributes().containsKey("value") ? tag : "annotation_runtime_attribute";
            return new Node(handler, "", node.attributes(), List.of(), node.origin());
        }
        if ("choose".equals(tag)) return annotationChoose(node);
        var children = new ArrayList<Node>();
        for (Node child : node.children()) {
            String childTag = child.tag();
            if (!"#text".equals(childTag) && !SCRIPT_HANDLERS.contains(childTag)) return null;
            Node nested = annotationNode(child, switch (childTag) {
                case "when" -> "if";
                case "otherwise" -> "script";
                default -> childTag;
            });
            if (nested == null) return null;
            children.add(nested);
        }
        return tag.equals(node.tag()) && children.equals(node.children()) ? node
                : new Node(tag, "", node.attributes(), children, node.origin());
    }

    private static Node annotationChoose(Node node) {
        var arms = new ArrayList<Node>();
        Node fallback = null;
        for (Node child : node.children()) {
            switch (child.tag()) {
                case "if", "when" -> {
                    Node arm = annotationNode(child, "when");
                    if (arm == null) return null;
                    arms.add(arm);
                }
                case "otherwise" -> {
                    if (fallback != null) return null;
                    fallback = annotationNode(child, "otherwise");
                    if (fallback == null) return null;
                }
                default -> {
                    // ChooseHandler ignores text and children without an if or otherwise handler.
                }
            }
        }
        if (fallback != null) arms.add(fallback);
        return new Node("choose", "", node.attributes(), arms, node.origin());
    }

    private static XMLInputFactory factory() {
        XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        // DOM-based MyBatis keeps CDATA separate from adjacent text nodes.
        factory.setProperty("http://java.sun.com/xml/stream/properties/report-cdata-event", true);
        factory.setXMLResolver((publicId, systemId, baseUri, namespace) -> {
            throw new XMLStreamException("External XML resources are disabled");
        });
        return factory;
    }

    private static Node readNode(XMLStreamReader reader, String path, Origin enclosing, int depth, boolean keyBody)
            throws XMLStreamException {
        // Feature 504: a file node's origin starts at its start tag's opening '<'. The start tag's
        // last line (`tagEnd`) still bounds the text spans and is kept for start-tag citations.
        // Annotation scripts cite their enclosing Java origin and are not located.
        int tagEnd = line(reader);
        int start = enclosing == null ? openLine(reader, tagEnd) : tagEnd;
        if (depth > MAX_DEPTH) {
            if (!keyBody) {
                throw new XMLStreamException("XML nesting limit", reader.getLocation());
            }
            // Stop building this key tree, but read past it so the main SQL can still be analyzed.
            skipNode(reader);
            return new Node(KEY_NESTING_LIMIT, "", Map.of(), List.of(),
                    new Origin(path, start, line(reader), EvidencePrecision.PARTIAL_LINE));
        }
        String tag = reader.getLocalName();
        var attrs = new LinkedHashMap<String, String>();
        for (int i = 0; i < reader.getAttributeCount(); i++) {
            String name = reader.getAttributeLocalName(i);
            String prefix = reader.getAttributePrefix(i);
            if (enclosing != null && prefix != null && !prefix.isEmpty()) {
                name = prefix + ":" + name;
            }
            attrs.putIfAbsent(name, reader.getAttributeValue(i));
        }
        var children = new ArrayList<Node>();
        boolean limited = false;
        boolean directKeyParent = enclosing == null && depth == 2 && (tag.equals("insert") || tag.equals("update"));
        var text = new StringBuilder();
        int textStart = tagEnd;
        int textEnd = tagEnd;
        while (reader.hasNext()) {
            int event = reader.next();
            if (event == XMLStreamConstants.CDATA) {
                addText(children, text, path, enclosing, textStart, textEnd);
                String value = reader.getText();
                text.append(value);
                int end = line(reader);
                addText(children, text, path, enclosing,
                        Math.max(tagEnd, end - (int) value.chars().filter(c -> c == '\n').count()), end);
                continue;
            }
            if (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.SPACE) {
                if (text.isEmpty()) {
                    String value = reader.getText();
                    textStart = Math.max(tagEnd, line(reader) - (int) value.chars().filter(c -> c == '\n').count());
                }
                text.append(reader.getText());
                textEnd = line(reader);
                continue;
            }
            addText(children, text, path, enclosing, textStart, textEnd);
            if (event == XMLStreamConstants.START_ELEMENT) {
                String child = reader.getLocalName();
                if (limited || (depth == 1 && tag.equals("mapper") && !MAPPED.contains(child) && !child.equals("sql"))
                        || (enclosing == null && child.equals("selectKey") && !directKeyParent)) {
                    skipNode(reader);
                } else {
                    Node parsed = readNode(reader, path, enclosing, depth + 1, keyBody || enclosing == null && child.equals("selectKey"));
                    if (keyBody && parsed.tag().equals(KEY_NESTING_LIMIT)) {
                        limited = true;
                    } else {
                        children.add(parsed);
                    }
                }
            }
            if (event == XMLStreamConstants.END_ELEMENT) {
                Origin origin = enclosing == null
                        ? new Origin(path, start, line(reader), EvidencePrecision.PARTIAL_LINE) : enclosing;
                return limited ? new Node(KEY_NESTING_LIMIT, "", attrs, List.of(), origin, tagEnd)
                        : new Node(tag, "", attrs, children, origin, tagEnd);
            }
        }
        throw new XMLStreamException("Unclosed XML element", reader.getLocation());
    }

    private static void skipNode(XMLStreamReader reader) throws XMLStreamException {
        int depth = 1;
        while (depth > 0 && reader.hasNext()) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) depth++;
            if (event == XMLStreamConstants.END_ELEMENT) depth--;
        }
    }

    private static void addText(List<Node> children, StringBuilder text, String path, Origin enclosing,
                                int start, int end) {
        if (text.isEmpty()) return;
        Origin origin = enclosing == null ? new Origin(path, start, end, EvidencePrecision.PARTIAL_LINE) : enclosing;
        children.add(new Node("#text", text.toString(), Map.of(), List.of(), origin));
        text.setLength(0);
    }

    private static void collect(Node mapper, List<Declaration> declarations, List<Fragment> fragments,
                                List<Mapper> mappers) {
        String namespace = mapper.attributes().get("namespace");
        if (namespace == null || namespace.isBlank()) namespace = "unknown.Mapper";
        mappers.add(new Mapper(namespace, mapper.origin(), mapper.tagEndLine()));
        for (Node node : mapper.children()) {
            String id = node.attributes().get("id");
            if (id == null || id.isBlank()) continue;
            String selector = node.attributes().getOrDefault("databaseId", "");
            String databaseId = selector.contains("${") ? null : selector;
            if (node.tag().equals("sql")) {
                fragments.add(new Fragment(namespace, id, databaseId, node));
            } else if (MAPPED.contains(node.tag())) {
                String driver = node.attributes().getOrDefault("lang", "xml");
                String reason = driver.equalsIgnoreCase("xml") || driver.equals(XML_LANGUAGE_DRIVER)
                        ? null : "unsupported_language_driver";
                declarations.add(statement(namespace, id, databaseId, node, reason));
            }
        }
    }

    private static Declaration statement(String namespace, String id, String databaseId, Node node, String driverIssue) {
        var keys = new ArrayList<KeyQuery>();
        var body = new ArrayList<Node>();
        for (Node child : node.children()) {
            if (child.tag().equals("selectKey") || child.tag().equals(KEY_NESTING_LIMIT)) {
                keys.add(keyQuery(namespace, id, child, driverIssue));
            } else {
                body.add(child);
            }
        }
        Node main = keys.isEmpty() ? node : new Node(node.tag(), node.text(), node.attributes(), body, node.origin());
        return declaration(namespace, id, databaseId, main, driverIssue).withKeyQueries(keys);
    }

    private static KeyQuery keyQuery(String namespace, String id, Node node, String driverIssue) {
        String selector = node.attributes().get("databaseId");
        // Empty here is an explicit database selector in MyBatis, while our empty string means default.
        String databaseId = selector == null ? "" : selector.isEmpty() || selector.contains("${") ? null : selector;
        String order = node.attributes().getOrDefault("order", "AFTER");
        if (!order.equals("BEFORE") && !order.equals("AFTER")) order = null;
        String mode = node.attributes().getOrDefault("statementType", "PREPARED");
        String issue = driverIssue;
        if (issue == null && order == null) {
            issue = "unresolved_key_order";
        } else if (issue == null && !mode.equals("PREPARED") && !mode.equals("STATEMENT")) {
            issue = "unsupported_key_statement_type";
        } else if (issue == null && node.tag().equals(KEY_NESTING_LIMIT)) {
            issue = "variant_limit";
        }
        var sql = new Node("select", node.text(), node.attributes(), node.children(), node.origin());
        return new KeyQuery(declaration(namespace, id, databaseId, sql, issue), order);
    }

    private static Declaration declaration(String namespace, String id, String databaseId, Node node, String issue) {
        var source = new StringBuilder();
        collectSourceText(node, source);
        return new Declaration(namespace, id, node.tag(), databaseId, null,
                node.origin(), node, source.toString().strip(), issue, Map.of());
    }

    private static void collectSourceText(Node node, StringBuilder source) {
        if (node.tag().equals("#text")) {
            if (!source.isEmpty()) source.append(' ');
            source.append(node.text());
        }
        for (Node child : node.children()) collectSourceText(child, source);
    }

    private static int line(XMLStreamReader reader) {
        return Math.max(1, reader.getLocation().getLineNumber());
    }

    /** The opening '<' line of the current start tag, or {@code tagEnd} when the reader declines. */
    private static int openLine(XMLStreamReader reader, int tagEnd) throws XMLStreamException {
        return reader instanceof XmlStartTagLines located ? located.startLine().orElse(tagEnd) : tagEnd;
    }

    private static void format(ExtractionContext context, String path, String reason, int line) {
        boolean located = line > 0;
        Origin origin = new Origin(path, located ? line : 1, located ? line : 1,
                located ? EvidencePrecision.EXACT_LINE : EvidencePrecision.FILE_LEVEL);
        context.emitBudgeted(new Diagnostic(FORMAT_CODE, DiagnosticSeverity.WARN,
                "MyBatis XML input could not be read as a safe mapper", List.of(), path,
                List.of(origin.evidence(Confidence.INFERRED, reason)),
                "Check the XML encoding and syntax or remove unsupported DOCTYPE declarations",
                "artifacts-1", "mybatis", Map.of("reason", reason, "sourcePath", path, "targetEmitted", false)));
    }
}
