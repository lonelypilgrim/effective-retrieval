package io.effective.retrieval.plugin.maven;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Feature 155 (O-1, FR-002/004/006/008) — the SHARED, single hardened-parse path for the Maven plugin. It
 * RE-IMPLEMENTS the {@code MavenProjectRootDetector} hardened {@code DocumentBuilderFactory} + cycle-guarded
 * ({@code visitedModuleRoots}) / path-escape-rejecting recursive {@code <modules>} walk VERBATIM (the same JAXP
 * feature set, the same {@code startsWith(projectRoot)} + {@code ..}-rejection rules, the slash-normalized
 * modulePath, NO new depth cap — F8), and ADDS the G1-scoped DIRECT-CHILD element reads 155 needs:
 *
 * <ul>
 *   <li>own GA from {@code /project/{groupId,artifactId,version}} + single-level {@code /project/parent/*}
 *       fallback (F1);</li>
 *   <li>dependencies ONLY from {@code /project/dependencies/dependency}, each dep's GA from its OWN direct
 *       {@code <groupId>}/{@code <artifactId>} (NEVER a nested {@code <exclusion>}, NEVER under
 *       {@code <dependencyManagement>}/{@code <profiles>}/{@code <build>}/{@code <reporting>}) — G1;</li>
 *   <li>submodules ONLY from {@code /project/modules/module} (direct child of a direct-child
 *       {@code <modules>}).</li>
 * </ul>
 *
 * <p>It returns a pure {@link ReactorModel}; it mints NO artifact/link (the core detector is untouched — O-1).
 * A {@code MavenReactorReaderSafeParseTest} pins the XXE/DOCTYPE/billion-laughs/path-escape/cycle behavior so
 * the reused hardening cannot silently drift; a {@code MavenReactorReaderDetectorParityTest} pins parity with
 * the core detector (Gate 2.5).
 */
public final class MavenReactorReader {

    static final String PRODUCER = MavenDiagnosticCodes.PRODUCER;
    private static final String GENERATION = "artifacts-1";

    /** Read the whole reactor from {@code projectRoot}. Returns an empty model when no root pom exists (D-1). */
    public ReactorModel read(Path projectRoot) {
        Path root = projectRoot.toAbsolutePath().normalize();
        Path pom = root.resolve("pom.xml");
        List<ParsedPom> poms = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        if (!Files.exists(pom)) {
            return new ReactorModel(List.of(), List.of());
        }
        walk(root, root, "root", poms, diagnostics, new LinkedHashSet<>());
        return new ReactorModel(poms, diagnostics);
    }

    private void walk(Path projectRoot, Path moduleRoot, String modulePath, List<ParsedPom> poms,
            List<Diagnostic> diagnostics, Set<Path> visitedModuleRoots) {
        if (!visitedModuleRoots.add(moduleRoot)) {
            return;
        }
        Path pom = moduleRoot.resolve("pom.xml");
        if (!Files.exists(pom)) {
            return;
        }
        ParsedPom parsed = parse(projectRoot, pom, modulePath, diagnostics);
        if (parsed == null) {
            return; // parse failed; diagnostic already recorded, walk continues elsewhere
        }
        poms.add(parsed);
        for (String module : parsed.declaredModules()) {
            Path childRoot = moduleRoot.resolve(module).normalize();
            if (!childRoot.startsWith(projectRoot)) {
                // Path-escape rejection (mirrors the detector). The declaredModules() filter already drops
                // ".."/absolute entries, but defense-in-depth on the resolved path.
                continue;
            }
            String childPath = childRoot.equals(projectRoot) ? "root"
                    : slash(projectRoot.relativize(childRoot).toString());
            walk(projectRoot, childRoot, childPath, poms, diagnostics, visitedModuleRoots);
        }
    }

    private ParsedPom parse(Path projectRoot, Path pom, String modulePath, List<Diagnostic> diagnostics) {
        Document document;
        try {
            var builder = harden().newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            builder.setErrorHandler(new DefaultHandler());
            document = builder.parse(pom.toFile());
        } catch (IOException | RuntimeException | org.xml.sax.SAXException
                 | javax.xml.parsers.ParserConfigurationException ex) {
            diagnostics.add(diagnostic(MavenDiagnosticCodes.POM_PARSE_FAILED, DiagnosticSeverity.WARN,
                    "Maven pom.xml could not be parsed and was skipped: " + relative(projectRoot, pom),
                    relative(projectRoot, pom),
                    Map.of("modulePath", modulePath, "exception", ex.getClass().getSimpleName())));
            return null;
        }
        Element project = document.getDocumentElement();
        if (project == null) {
            diagnostics.add(diagnostic(MavenDiagnosticCodes.POM_PARSE_FAILED, DiagnosticSeverity.WARN,
                    "Maven pom.xml has no <project> root and was skipped: " + relative(projectRoot, pom),
                    relative(projectRoot, pom), Map.of("modulePath", modulePath)));
            return null;
        }

        Element parent = firstChildElement(project, "parent");
        String parentGroupId = parent == null ? null : childText(parent, "groupId");
        String parentArtifactId = parent == null ? null : childText(parent, "artifactId");
        String parentVersion = parent == null ? null : childText(parent, "version");
        String parentGa = (parentGroupId != null && parentArtifactId != null)
                ? parentGroupId + ":" + parentArtifactId : null;

        // Own GA via single-level <parent> fallback (F1).
        String ownGroupId = childText(project, "groupId");
        String ownArtifactId = childText(project, "artifactId");
        String ownVersion = childText(project, "version");
        boolean versionInherited = ownVersion == null && parentVersion != null;
        String groupId = ownGroupId != null ? ownGroupId : parentGroupId;
        String version = ownVersion != null ? ownVersion : parentVersion;
        String packaging = textOrDefault(childText(project, "packaging"), "jar");
        boolean versionLiteral = version != null && !versionInherited && !version.contains("${");

        List<String> declaredModules = readModules(project);
        List<ParsedDependency> dependencies = readDependencies(project);

        return new ParsedPom(modulePath, groupId, ownArtifactId, version, versionLiteral, packaging, parentGa,
                "root".equals(modulePath), declaredModules, dependencies, relative(projectRoot, pom));
    }

    /** {@code /project/modules/module} ONLY — direct child of a direct-child {@code <modules>} (G1). */
    private static List<String> readModules(Element project) {
        List<String> modules = new ArrayList<>();
        Element modulesElement = firstChildElement(project, "modules");
        if (modulesElement == null) {
            return modules;
        }
        for (Element module : childElements(modulesElement, "module")) {
            String text = module.getTextContent();
            if (text == null || text.isBlank()) {
                continue;
            }
            String normalized = slash(Path.of(text.trim()).normalize().toString());
            if (!normalized.startsWith("..") && !Path.of(normalized).isAbsolute() && !normalized.isBlank()
                    && !".".equals(normalized)) {
                modules.add(normalized);
            }
        }
        return modules;
    }

    /** {@code /project/dependencies/dependency} ONLY; GA from each dep's OWN direct children (G1). */
    private static List<ParsedDependency> readDependencies(Element project) {
        List<ParsedDependency> deps = new ArrayList<>();
        Element dependencies = firstChildElement(project, "dependencies");
        if (dependencies == null) {
            return deps;
        }
        for (Element dependency : childElements(dependencies, "dependency")) {
            String groupId = childText(dependency, "groupId");
            String artifactId = childText(dependency, "artifactId");
            if (groupId == null || artifactId == null) {
                continue; // a malformed dep with no GA is not a reactor edge candidate
            }
            deps.add(new ParsedDependency(groupId, artifactId, childText(dependency, "version"),
                    textOrDefault(childText(dependency, "scope"), "compile"),
                    childText(dependency, "type"), childText(dependency, "classifier"),
                    Boolean.parseBoolean(textOrDefault(childText(dependency, "optional"), "false"))));
        }
        return deps;
    }

    // ===== hardened DocumentBuilderFactory (VERBATIM from MavenProjectRootDetector:121-132) =====

    private static DocumentBuilderFactory harden() throws javax.xml.parsers.ParserConfigurationException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        setFeatureIfSupported(factory, "http://xml.org/sax/features/external-general-entities", false);
        setFeatureIfSupported(factory, "http://xml.org/sax/features/external-parameter-entities", false);
        setFeatureIfSupported(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        setAttributeIfSupported(factory, XMLConstants.ACCESS_EXTERNAL_DTD, "");
        setAttributeIfSupported(factory, XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setExpandEntityReferences(false);
        factory.setXIncludeAware(false);
        return factory;
    }

    private static void setFeatureIfSupported(DocumentBuilderFactory factory, String feature, boolean value) {
        try {
            factory.setFeature(feature, value);
        } catch (javax.xml.parsers.ParserConfigurationException ignored) {
            // The entity resolver + external-access attributes still prevent local/network loading.
        }
    }

    private static void setAttributeIfSupported(DocumentBuilderFactory factory, String attribute, String value) {
        try {
            factory.setAttribute(attribute, value);
        } catch (IllegalArgumentException ignored) {
            // Older JAXP providers may not expose this attribute.
        }
    }

    // ===== DOM direct-child helpers (NEVER getElementsByTagName — namespace/descendant-wide; G1) =====

    private static Element firstChildElement(Element parent, String name) {
        for (Element child : childElements(parent, name)) {
            return child;
        }
        return null;
    }

    private static List<Element> childElements(Element parent, String name) {
        List<Element> result = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node.getNodeType() == Node.ELEMENT_NODE && name.equals(localName((Element) node))) {
                result.add((Element) node);
            }
        }
        return result;
    }

    private static String localName(Element element) {
        String local = element.getLocalName();
        return local != null ? local : element.getTagName();
    }

    /** Direct-child element text, trimmed; null when absent/blank. */
    private static String childText(Element parent, String name) {
        Element child = firstChildElement(parent, name);
        if (child == null) {
            return null;
        }
        String text = child.getTextContent();
        return text == null || text.isBlank() ? null : text.trim();
    }

    private static String textOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String slash(String path) {
        return path.replace('\\', '/');
    }

    private static String relative(Path projectRoot, Path file) {
        try {
            return slash(projectRoot.relativize(file.toAbsolutePath().normalize()).toString());
        } catch (IllegalArgumentException ex) {
            return slash(file.toString());
        }
    }

    private static Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message,
            String sourceLocation, Map<String, Object> details) {
        return new Diagnostic(code, severity, message, List.of(), sourceLocation, List.of(),
                "Inspect the pom.xml or exclude it from indexing.", GENERATION, PRODUCER, details);
    }

    /**
     * One parsed reactor pom. {@code artifactId} is the pom's own {@code <artifactId>} (an artifactId is
     * never inherited in Maven); {@code groupId}/{@code version} apply the single-level {@code <parent>}
     * fallback (F1). {@code groupId}/{@code version} may be null when neither own nor parent supplies them
     * (the artifact extractor then emits {@code maven.module_ga_unresolved} + NO artifact).
     */
    public record ParsedPom(String modulePath, String groupId, String artifactId, String version,
            boolean versionLiteral, String packaging, String parentGa, boolean reactorRoot,
            List<String> declaredModules, List<ParsedDependency> dependencies, String pomPath) {
        public ParsedPom {
            declaredModules = List.copyOf(declaredModules == null ? List.of() : declaredModules);
            dependencies = List.copyOf(dependencies == null ? List.of() : dependencies);
        }
    }

    /** One raw {@code /project/dependencies/dependency}. {@code scope} defaults to {@code compile} (G3). */
    public record ParsedDependency(String groupId, String artifactId, String version, String scope,
            String type, String classifier, boolean optional) {
    }
}
