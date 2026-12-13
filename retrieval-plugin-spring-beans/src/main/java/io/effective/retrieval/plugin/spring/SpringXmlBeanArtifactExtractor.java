package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import io.effective.retrieval.core.api.plugin.sdk.XmlStartTagLines;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

public class SpringXmlBeanArtifactExtractor {
    private static final String PRODUCER = "spring-beans";
    private static final String DEFAULT_GENERATION = "artifacts-1";
    private static final String SPRING_BEANS_NAMESPACE = "springframework.org/schema/beans";

    public List<Artifact> extract(Path projectRoot) {
        return extractWithDiagnostics(projectRoot).artifacts();
    }

    public SpringXmlExtractionResult extractWithDiagnostics(Path projectRoot) {
        Path root = resolveProjectRoot(projectRoot);
        return extractWithDiagnostics(root, new ProjectProfile("spring-xml-default", root, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), DEFAULT_GENERATION));
    }

    public SpringXmlExtractionResult extractWithDiagnostics(Path projectRoot, ProjectProfile profile) {
        SourceRootResolution resolution = resolveSourceRoots(projectRoot, profile);
        List<Artifact> artifacts = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>(resolution.diagnostics());
        List<Link> injectionLinks = new ArrayList<>();
        String generationId = generationId(profile);
        for (SourceRoot sourceRoot : resolution.roots()) {
            for (Path file : SpringXmlParserUtils.xmlFiles(sourceRoot.path(), sourceRoot.projectRoot())) {
                parseFile(sourceRoot, file, artifacts, diagnostics, injectionLinks, generationId);
            }
        }
        return new SpringXmlExtractionResult(artifacts, diagnostics, injectionLinks);
    }

    private void parseFile(SourceRoot sourceRoot, Path file, List<Artifact> artifacts,
            List<Diagnostic> diagnostics, List<Link> injectionLinks, String generationId) {
        XmlStartTagLines reader = null;
        try {
            if (Files.isDirectory(file)) {
                throw new IOException("Path is a directory");
            }
            // Feature 504: one read. The strict UTF-8 check keeps today's read failure for a
            // non-UTF-8 file (it was Files.readAllLines'); the SDK wrapper then gives each start
            // tag's '<' line, replacing the backward line scan.
            byte[] content = SpringXmlParserUtils.readStrictUtf8(file);
            reader = XmlStartTagLines.open(SpringXmlParserUtils.xmlInputFactory(), content);
            boolean rootSeen = false;
            boolean springBeansDocument = false;
            ArrayDeque<ElementFrame> stack = new ArrayDeque<>();
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    if (!rootSeen) {
                        rootSeen = true;
                        springBeansDocument = isSpringBeansRoot(reader);
                    }
                    if (springBeansDocument) {
                        emitInjectionLink(reader, stack, sourceRoot, file, injectionLinks, generationId);
                    }
                    BeanElement bean = springBeansDocument && "bean".equals(reader.getLocalName())
                            ? beanElement(reader, reader.startLine().orElse(SpringXmlParserUtils.line(reader)))
                            : null;
                    stack.push(new ElementFrame(reader.getLocalName(), bean));
                } else if (event == XMLStreamConstants.END_ELEMENT && !stack.isEmpty()) {
                    ElementFrame frame = stack.pop();
                    if (frame.bean() != null) {
                        addBean(sourceRoot, file, frame.bean(), SpringXmlParserUtils.line(reader), artifacts, diagnostics, generationId);
                    }
                }
            }
        } catch (IOException ex) {
            diagnostics.add(diagnostic(SpringExtractionDiagnosticCodes.READ_FAILURE, DiagnosticSeverity.WARN,
                    "Spring XML file could not be read.", sourceRoot.projectRoot(), file,
                    "Fix file permissions or exclude this Spring XML file.", generationId,
                    operationalDetails(SpringExtractionDiagnosticCodes.READ_FAILURE, sourceRoot, file,
                            Map.of("exception", ex.getClass().getName()))));
        } catch (XMLStreamException ex) {
            diagnostics.add(diagnostic(SpringExtractionDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                    "Spring XML file could not be parsed.", sourceRoot.projectRoot(), file,
                    "Fix XML syntax or exclude this Spring XML file.", generationId,
                    operationalDetails(SpringExtractionDiagnosticCodes.PARSE_FAILURE, sourceRoot, file,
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

    private void addBean(SourceRoot sourceRoot, Path file, BeanElement bean, int lineEnd,
            List<Artifact> artifacts, List<Diagnostic> diagnostics, String generationId) {
        List<String> missing = new ArrayList<>();
        if (bean.id() == null || bean.id().isBlank()) {
            missing.add("id");
        }
        if (bean.className() == null || bean.className().isBlank()) {
            missing.add("class");
        }
        if (!missing.isEmpty()) {
            diagnostics.add(missingAttributeDiagnostic(sourceRoot.projectRoot(), file, missing, bean.lineStart(),
                    lineEnd, generationId));
            return;
        }
        String sourcePath = SpringXmlParserUtils.relativize(sourceRoot.projectRoot(), file);
        List<String> aliases = aliases(bean.name());
        Evidence evidence = new Evidence(PRODUCER, sourcePath, bean.lineStart(), lineEnd, bean.id(),
                "Spring XML bean declaration", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("className", bean.className());
        if (!aliases.isEmpty()) {
            fields.put("aliases", aliases);
        }
        fields.put("xmlSource", "spring-xml");
        String searchableText = String.join(" ", List.of(bean.id(), bean.className(), String.join(" ", aliases)));
        artifacts.add(new Artifact(ArtifactIds.springBean(bean.id()), "spring.bean", sourceRoot.module(), bean.id(),
                bean.className(), "Spring XML bean " + bean.id(), searchableText, sourcePath, fields, PRODUCER,
                generationId, List.of(evidence)));
    }

    private Diagnostic missingAttributeDiagnostic(Path projectRoot, Path file, List<String> missing,
            int lineStart, int lineEnd, String generationId) {
        String sourcePath = SpringXmlParserUtils.relativize(projectRoot, file);
        Evidence evidence = new Evidence(PRODUCER, sourcePath, lineStart, lineEnd,
                SpringExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE,
                "Spring XML bean is missing required attributes.", Confidence.HEURISTIC,
                EvidencePrecision.EXACT_RANGE);
        return new Diagnostic(SpringExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE, DiagnosticSeverity.WARN,
                "Spring XML bean declaration is missing required attributes.", List.of(), sourcePath,
                List.of(evidence), "Add id and class attributes or exclude this incomplete bean declaration.",
                generationId, PRODUCER, xmlMissingAttributeDetails(sourcePath, missing, lineStart, lineEnd));
    }

    private BeanElement beanElement(XMLStreamReader reader, int lineStart) {
        return new BeanElement(SpringXmlParserUtils.attribute(reader, "id"),
                SpringXmlParserUtils.attribute(reader, "class"),
                SpringXmlParserUtils.attribute(reader, "name"), lineStart);
    }

    private void emitInjectionLink(XmlStartTagLines reader, ArrayDeque<ElementFrame> stack,
            SourceRoot sourceRoot, Path file, List<Link> injectionLinks, String generationId)
            throws XMLStreamException {
        String localName = reader.getLocalName();
        String ref;
        String injectionKind;
        switch (localName) {
            case "property" -> {
                ref = SpringXmlParserUtils.attribute(reader, "ref");
                injectionKind = "property";
            }
            case "constructor-arg" -> {
                ref = SpringXmlParserUtils.attribute(reader, "ref");
                injectionKind = "constructor-arg";
            }
            case "ref" -> {
                ref = SpringXmlParserUtils.attribute(reader, "bean");
                if (ref == null) {
                    ref = SpringXmlParserUtils.attribute(reader, "local");
                }
                injectionKind = "nested-ref";
            }
            default -> { return; }
        }
        if (ref == null || ref.isBlank()) {
            return;
        }
        String sourceBeanId = currentBeanId(stack);
        if (sourceBeanId == null) {
            return;
        }
        // The id keeps the start tag's last line, a discriminator (feature 504 FR-006); the
        // evidence cites the start tag from its '<' line.
        int tagEndLine = SpringXmlParserUtils.line(reader);
        int openLine = reader.startLine().orElse(tagEndLine);
        String sourcePath = SpringXmlParserUtils.relativize(sourceRoot.projectRoot(), file);
        String sourceArtifactId = ArtifactIds.springBean(sourceBeanId);
        String targetArtifactId = ArtifactIds.springBean(ref);
        String linkId = "injects:" + sourceArtifactId + ":" + targetArtifactId + ":" + injectionKind + ":L" + tagEndLine;
        // The <property>/<constructor-arg>/<ref> start tag carrying the ref IS the whole fact, so its
        // lines fully bound it (feature 338; a multi-line start tag is a range, feature 504).
        Evidence evidence = openLine == tagEndLine
                ? new Evidence(SpringExtractionDiagnosticCodes.XML_PRODUCER, sourcePath,
                        tagEndLine, tagEndLine, ref, "Spring XML injection declaration", Confidence.EXACT,
                        EvidencePrecision.EXACT_LINE)
                : new Evidence(SpringExtractionDiagnosticCodes.XML_PRODUCER, sourcePath,
                        openLine, tagEndLine, ref, "Spring XML injection declaration", Confidence.EXACT,
                        EvidencePrecision.EXACT_RANGE);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("injectionKind", injectionKind);
        injectionLinks.add(new Link(linkId, sourceArtifactId, targetArtifactId, "injects",
                Confidence.EXACT, "Spring XML injection declaration", fields,
                SpringExtractionDiagnosticCodes.XML_PRODUCER, generationId, List.of(evidence)));
    }

    private String currentBeanId(ArrayDeque<ElementFrame> stack) {
        for (ElementFrame frame : stack) {
            if (frame.bean() != null && frame.bean().id() != null && !frame.bean().id().isBlank()) {
                return frame.bean().id();
            }
        }
        return null;
    }

    private boolean isSpringBeansRoot(XMLStreamReader reader) {
        String namespace = reader.getNamespaceURI();
        return "beans".equals(reader.getLocalName())
                || namespace != null && namespace.contains(SPRING_BEANS_NAMESPACE);
    }

    private List<String> aliases(String name) {
        if (name == null || name.isBlank()) {
            return List.of();
        }
        return Arrays.stream(name.trim().split("[\\s,;]+"))
                .filter(alias -> !alias.isBlank())
                .distinct()
                .toList();
    }


    private SourceRootResolution resolveSourceRoots(Path projectRoot, ProjectProfile profile) {
        Path root = resolveProjectRoot(projectRoot);
        List<SourceRoot> roots = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<ProjectProfileRootResolver.ResolvedRoot> configuredResources = ProjectProfileRootResolver.resolve(profile,
                ProjectProfileRootKinds.RESOURCE_MAIN,
                ProjectProfileRootKinds.RESOURCE_TEST);
        String generationId = generationId(profile);
        if (configuredResources.isEmpty()) {
            Path fallback = root.resolve("src/main/resources").normalize();
            diagnostics.add(diagnostic(SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK, DiagnosticSeverity.WARN,
                    "No Spring XML resource roots configured; using src/main/resources fallback.", root, fallback,
                    "Configure projectProfile.sourceRoots.resources to avoid fallback.", generationId,
                    rootDetails(SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK, root, fallback,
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
                diagnostics.add(diagnostic(SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, DiagnosticSeverity.WARN,
                        "Configured Spring XML resource root escapes project root: " + configured.path(),
                        root, sourceRoot, "Use project-relative Spring XML resource roots.", generationId,
                        rootDetails(SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, root, sourceRoot,
                                configured.kind().name(), configured.configuredKey())));
                continue;
            }
            if (!Files.exists(sourceRoot)) {
                diagnostics.add(diagnostic(SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, DiagnosticSeverity.WARN,
                        "Configured Spring XML resource root does not exist: " + configured.path(), root, sourceRoot,
                        "Remove the missing root or create it.", generationId,
                        rootDetails(SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, root, sourceRoot,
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
        details.put("path", SpringXmlParserUtils.relativize(projectRoot, path));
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
        details.put("path", SpringXmlParserUtils.relativize(sourceRoot.projectRoot(), file));
        details.put("rootKind", sourceRoot.rootKind());
        String legacyCode = legacyCode(code);
        if (legacyCode != null) {
            details.put("legacyCode", legacyCode);
        }
        details.putAll(extra);
        return Map.copyOf(details);
    }

    private Map<String, Object> xmlMissingAttributeDetails(String sourcePath, List<String> missing, int lineStart,
            int lineEnd) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", sourcePath);
        details.put("element", "bean");
        details.put("missingAttributes", List.copyOf(missing));
        details.put("lineStart", lineStart);
        details.put("lineEnd", lineEnd);
        details.put("legacyCode", "spring.xml_missing_required_attribute");
        return Map.copyOf(details);
    }

    private String legacyCode(String code) {
        if (SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK.equals(code)) {
            return "spring.source_root_fallback";
        }
        if (SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING.equals(code)) {
            return "spring.source_root_missing";
        }
        if (SpringExtractionDiagnosticCodes.PARSE_FAILURE.equals(code)) {
            return "spring.parse_failure";
        }
        if (SpringExtractionDiagnosticCodes.READ_FAILURE.equals(code)) {
            return "spring.read_failure";
        }
        return null;
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, Path projectRoot, Path path,
            String action, String generationId, Map<String, Object> details) {
        String sourcePath = SpringXmlParserUtils.relativize(projectRoot, path);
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

    private String message(Exception ex) {
        return ex.getMessage() == null ? ex.getClass().getName() : ex.getMessage();
    }

    private record SourceRoot(Path projectRoot, Path path, String module, String rootKind) {
    }

    private record SourceRootResolution(List<SourceRoot> roots, List<Diagnostic> diagnostics) {
    }

    private record ElementFrame(String localName, BeanElement bean) {
    }

    private record BeanElement(String id, String className, String name, int lineStart) {
    }
}
