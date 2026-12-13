package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;
import io.effective.retrieval.core.api.model.ProjectProfileRootKind;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.io.StringReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

public class MavenProjectRootDetector {
    // Feature 252 (FR-005): per-class JUL logger for the per-parse XML-hardening probe diagnostics. JUL
    // defaults to stderr (no ConsoleHandler/stdout sink) so MCP stdio JSON-RPC framing is not corrupted
    // (FR-009). These probes run on EVERY parse, so they log at FINEST (FR-002/FR-006).
    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(MavenProjectRootDetector.class.getName());

    static final String PRODUCER = "indexing-coordinator";
    static final String GENERATION = "profile-resolution";

    public MavenModuleInventory detect(Path projectRoot) {
        Path root = projectRoot.toAbsolutePath().normalize();
        Path pom = root.resolve("pom.xml");
        if (!Files.exists(pom)) {
            // Feature 349 (FR-022): this detector no longer emits `profile.source_root_fallback`.
            // A missing root pom is not a fallback — it is one detector finding nothing, which is
            // ordinary on every Gradle, component and Bazel repository. The diagnostic now has ONE
            // producer and ONE condition: `ProjectProfileResolver`'s terminal branch, when the
            // COMPLETE scan produced no roots at all. The `missing_root_pom` reason value is retained
            // and stays reachable there (FR-022a), so nothing is renamed or removed (FR-023).
            //
            // The eager emission was also incoherent before: the Gradle/component success branch
            // dropped this inventory's diagnostics entirely, so an OFBiz-shaped project never saw it.
            return new MavenModuleInventory(null, List.of(), List.of(), List.of(), List.of());
        }

        List<Diagnostic> diagnostics = new ArrayList<>();
        // Feature 122 (D2): the dependency/property version tuples surfaced off the SAME hardened DOM pass.
        List<PomVersionTuple> pomEvidence = new ArrayList<>();
        DeclaredModules declaredModules = declaredModules(root, pom, "pom.xml");
        diagnostics.addAll(declaredModules.diagnostics());
        pomEvidence.addAll(declaredModules.pomEvidence());
        Set<String> modules = new LinkedHashSet<>();
        List<ProjectProfileRootResolver.ResolvedRoot> roots = new ArrayList<>();
        if (declaredModules.parsedWithNoModules()) {
            // Feature 349 (FR-010a): a root pom that declares NO <modules> is a single-module
            // project, and it appears in no <modules> chain — so before this feature it resolved
            // ZERO Maven roots and fell through to the terminal fallback, which types java.source
            // and nothing else. None of this class's eight prior tests covered that shape.
            //
            // An AGGREGATOR root's own conventional directories are deliberately NOT attached here
            // (FR-010b): the filesystem complement resolves them with its own origin, and the
            // differing provenance between the two cases is a documented decision.
            modules.add(MavenModuleRootSentinel.ROOT);
            for (ProjectProfileRootKind conventionalKind : ConventionalSourceLayout.kindOrder()) {
                addRootIfPresent(root, root, MavenModuleRootSentinel.ROOT, conventionalKind,
                        conventionalKind.name(),
                        ConventionalSourceLayout.directoriesByKind().get(conventionalKind), roots);
            }
        }
        collectModules(root, root, "", declaredModules.modules(), modules, roots, diagnostics, pomEvidence,
                new LinkedHashSet<>());
        roots.sort(Comparator.comparing(ProjectProfileRootResolver.ResolvedRoot::path));
        return new MavenModuleInventory("pom.xml", modules.stream().sorted().toList(), List.copyOf(roots),
                List.copyOf(diagnostics), List.copyOf(pomEvidence));
    }

    private void collectModules(
            Path projectRoot,
            Path parentRoot,
            String parentModulePath,
            List<String> declaredModules,
            Set<String> modules,
            List<ProjectProfileRootResolver.ResolvedRoot> roots,
            List<Diagnostic> diagnostics,
            List<PomVersionTuple> pomEvidence,
            Set<Path> visitedModuleRoots
    ) {
        for (String module : declaredModules.stream().sorted().toList()) {
            String modulePath = parentModulePath.isBlank() ? module : parentModulePath + "/" + module;
            Path moduleRoot = parentRoot.resolve(module).normalize();
            if (!moduleRoot.startsWith(projectRoot) || !Files.isDirectory(moduleRoot)) {
                diagnostics.add(diagnostic(ProfileDiagnosticCodes.SOURCE_ROOT_SKIPPED, DiagnosticSeverity.WARN,
                        "Maven module was skipped because its directory is missing or outside the project root.",
                        Map.of("modulePath", modulePath, "reason", "missing_module_directory")));
                continue;
            }
            if (!visitedModuleRoots.add(moduleRoot)) {
                continue;
            }
            modules.add(modulePath);
            // Feature 349: child paths come from the ONE shared definition (FR-001a).
            for (ProjectProfileRootKind conventionalKind : ConventionalSourceLayout.kindOrder()) {
                addRootIfPresent(projectRoot, moduleRoot, modulePath, conventionalKind,
                        conventionalKind.name(),
                        ConventionalSourceLayout.directoriesByKind().get(conventionalKind), roots);
            }

            Path modulePom = moduleRoot.resolve("pom.xml");
            if (Files.exists(modulePom)) {
                DeclaredModules nestedModules = declaredModules(projectRoot, modulePom, modulePath + "/pom.xml");
                diagnostics.addAll(nestedModules.diagnostics());
                pomEvidence.addAll(nestedModules.pomEvidence());
                collectModules(projectRoot, moduleRoot, modulePath, nestedModules.modules(), modules, roots,
                        diagnostics, pomEvidence, visitedModuleRoots);
            }
        }
    }

    private void addRootIfPresent(
            Path projectRoot,
            Path moduleRoot,
            String modulePath,
            ProjectProfileRootKind kind,
            String configuredKey,
            String childPath,
            List<ProjectProfileRootResolver.ResolvedRoot> roots
    ) {
        Path root = moduleRoot.resolve(childPath).normalize();
        if (!Files.isDirectory(root) || containsTarget(root)) {
            return;
        }
        String relative = slash(projectRoot.relativize(root).toString());
        roots.add(new ProjectProfileRootResolver.ResolvedRoot(kind, configuredKey, relative,
                "maven-inferred", modulePath, true, null));
    }

    private boolean containsTarget(Path path) {
        for (Path part : path) {
            if ("target".equals(part.toString())) {
                return true;
            }
        }
        return false;
    }

    private DeclaredModules declaredModules(Path projectRoot, Path pom, String pomPath) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            setFeatureIfSupported(factory, "http://xml.org/sax/features/external-general-entities", false);
            setFeatureIfSupported(factory, "http://xml.org/sax/features/external-parameter-entities", false);
            setFeatureIfSupported(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            setAttributeIfSupported(factory, XMLConstants.ACCESS_EXTERNAL_DTD, "");
            setAttributeIfSupported(factory, XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setExpandEntityReferences(false);
            factory.setXIncludeAware(false);
            var builder = factory.newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            builder.setErrorHandler(new DefaultHandler());
            var document = builder.parse(pom.toFile());
            var nodes = document.getElementsByTagName("module");
            // Feature 349 (FR-010a): the RAW count, before validation. A pom that declares modules
            // which are all rejected is an AGGREGATOR with bad paths, not a single-module project —
            // and only the raw count can tell those apart.
            int declaredModuleElements = nodes.getLength();
            List<String> modules = new ArrayList<>();
            List<Diagnostic> diagnostics = new ArrayList<>();
            for (int index = 0; index < nodes.getLength(); index++) {
                String module = nodes.item(index).getTextContent();
                if (module == null || module.isBlank()) {
                    continue;
                }
                String normalized = slash(Path.of(module.trim()).normalize().toString());
                if (!normalized.startsWith("..") && !Path.of(normalized).isAbsolute()) {
                    modules.add(normalized);
                } else {
                    diagnostics.add(diagnostic(ProfileDiagnosticCodes.SOURCE_ROOT_SKIPPED, DiagnosticSeverity.WARN,
                            "Maven module was skipped because its path is outside the project root.",
                            Map.of("pomPath", pomPath, "modulePath", normalized, "reason", "invalid_module_path")));
                }
            }
            // Feature 122 (D2): walk <dependencies>/<dependency> + <properties> off the SAME parsed Document
            // (no second parse, no second DocumentBuilderFactory). Core classifies NOTHING — it surfaces
            // generic coordinate/exactVersion/inferredRange tuples; the plugin maps coordinates → bands.
            List<PomVersionTuple> pomEvidence = collectPomVersionTuples(projectRoot, pom, document);
            return new DeclaredModules(modules, diagnostics, pomEvidence, declaredModuleElements);
        } catch (IOException | RuntimeException | org.xml.sax.SAXException
                 | javax.xml.parsers.ParserConfigurationException ex) {
            return new DeclaredModules(List.of(), List.of(diagnostic(
                    ProfileDiagnosticCodes.SOURCE_ROOT_SKIPPED,
                    DiagnosticSeverity.WARN,
                    "Maven pom.xml was skipped because it could not be parsed.",
                    Map.of("pomPath", pomPath, "reason", "pom_parse_failed",
                            "exception", ex.getClass().getSimpleName()))), List.of(), 0);
        }
    }

    /**
     * Feature 122 (D2): reads the literal/managed dependency versions off an already-parsed pom Document.
     * Resolves a single-level {@code ${prop}} against the pom's own {@code <properties>}; an unresolved
     * placeholder is surfaced as an {@code inferredRange} (the plugin decides INFERRED), a literal as an
     * {@code exactVersion}. NO band/framework classification happens here.
     */
    private List<PomVersionTuple> collectPomVersionTuples(Path projectRoot, Path pom, org.w3c.dom.Document document) {
        Map<String, String> properties = readProperties(document);
        String relativePomPath = slash(projectRoot.relativize(pom).toString());
        List<PomVersionTuple> tuples = new ArrayList<>();
        var dependencyNodes = document.getElementsByTagName("dependency");
        for (int i = 0; i < dependencyNodes.getLength(); i++) {
            if (!(dependencyNodes.item(i) instanceof org.w3c.dom.Element dependency)) {
                continue;
            }
            String groupId = childText(dependency, "groupId");
            String artifactId = childText(dependency, "artifactId");
            String version = childText(dependency, "version");
            if (groupId == null || groupId.isBlank() || artifactId == null || artifactId.isBlank()
                    || version == null || version.isBlank()) {
                continue;
            }
            String coordinate = groupId.trim() + ":" + artifactId.trim();
            String trimmedVersion = version.trim();
            if (isPlaceholder(trimmedVersion)) {
                String resolved = resolvePlaceholder(trimmedVersion, properties);
                if (resolved != null) {
                    tuples.add(new PomVersionTuple(relativePomPath, coordinate, resolved, null));
                } else {
                    tuples.add(new PomVersionTuple(relativePomPath, coordinate, null, trimmedVersion));
                }
            } else {
                tuples.add(new PomVersionTuple(relativePomPath, coordinate, trimmedVersion, null));
            }
        }
        return tuples;
    }

    /**
     * Feature 241 (FR-001, D5, ledger #5): resolve the project's Maven compiler Java major version from
     * the root {@code pom.xml}, reading BOTH the {@code <properties>} map ({@code maven.compiler.release}
     * preferred, else {@code .source}/{@code .target}) AND the {@code maven-compiler-plugin}
     * {@code <configuration>} ({@code <release>}/{@code <source>}/{@code <target>}) — projects commonly
     * set it only in plugin config (ER's own root pom sets it both ways). Returns empty when no pom or
     * no compiler signal is present; this is the MAVEN tier of the language-level resolver. Best-effort
     * and secure-DOM (no external entities); a parse failure yields empty (the resolver falls through to
     * the running-JDK tier).
     *
     * @param projectRoot the indexed project root (its {@code pom.xml} is consulted)
     * @return the Maven compiler Java major (e.g. 17, 21, 25), or empty if none detectable
     */
    public Optional<Integer> mavenCompilerMajor(Path projectRoot) {
        if (projectRoot == null) {
            return Optional.empty();
        }
        Path pom = projectRoot.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) {
            return Optional.empty();
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            setFeatureIfSupported(factory, "http://xml.org/sax/features/external-general-entities", false);
            setFeatureIfSupported(factory, "http://xml.org/sax/features/external-parameter-entities", false);
            setFeatureIfSupported(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            setAttributeIfSupported(factory, XMLConstants.ACCESS_EXTERNAL_DTD, "");
            setAttributeIfSupported(factory, XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setExpandEntityReferences(false);
            factory.setXIncludeAware(false);
            var builder = factory.newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            builder.setErrorHandler(new DefaultHandler());
            var document = builder.parse(pom.toFile());
            // Tier A: <properties> (release > source > target).
            Map<String, String> properties = readProperties(document);
            Optional<Integer> fromProperties = firstCompilerMajor(
                    properties.get("maven.compiler.release"),
                    properties.get("maven.compiler.source"),
                    properties.get("maven.compiler.target"));
            if (fromProperties.isPresent()) {
                return fromProperties;
            }
            // Tier B: maven-compiler-plugin <configuration> <release>/<source>/<target>.
            return compilerPluginMajor(document, properties);
        } catch (IOException | RuntimeException | org.xml.sax.SAXException
                 | javax.xml.parsers.ParserConfigurationException ex) {
            return Optional.empty();
        }
    }

    private Optional<Integer> compilerPluginMajor(org.w3c.dom.Document document, Map<String, String> properties) {
        var plugins = document.getElementsByTagName("plugin");
        for (int i = 0; i < plugins.getLength(); i++) {
            if (!(plugins.item(i) instanceof org.w3c.dom.Element plugin)) {
                continue;
            }
            String artifactId = childText(plugin, "artifactId");
            if (!"maven-compiler-plugin".equals(artifactId)) {
                continue;
            }
            var configs = plugin.getElementsByTagName("configuration");
            for (int c = 0; c < configs.getLength(); c++) {
                if (!(configs.item(c) instanceof org.w3c.dom.Element configuration)) {
                    continue;
                }
                Optional<Integer> major = firstCompilerMajor(
                        resolveCompilerValue(childText(configuration, "release"), properties),
                        resolveCompilerValue(childText(configuration, "source"), properties),
                        resolveCompilerValue(childText(configuration, "target"), properties));
                if (major.isPresent()) {
                    return major;
                }
            }
        }
        return Optional.empty();
    }

    private static String resolveCompilerValue(String value, Map<String, String> properties) {
        if (value != null && isPlaceholder(value.trim())) {
            return resolvePlaceholder(value.trim(), properties);
        }
        return value;
    }

    private static Optional<Integer> firstCompilerMajor(String... candidates) {
        for (String candidate : candidates) {
            Optional<Integer> major = compilerMajor(candidate);
            if (major.isPresent()) {
                return major;
            }
        }
        return Optional.empty();
    }

    /** Parse a compiler level token: {@code "1.8"} → 8, {@code "21"} → 21; null/blank/non-numeric → empty. */
    static Optional<Integer> compilerMajor(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return Optional.empty();
        }
        if (trimmed.startsWith("1.")) {
            trimmed = trimmed.substring(2);
        }
        try {
            int major = Integer.parseInt(trimmed);
            return major > 0 ? Optional.of(major) : Optional.empty();
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    private Map<String, String> readProperties(org.w3c.dom.Document document) {
        Map<String, String> properties = new LinkedHashMap<>();
        var propertiesNodes = document.getElementsByTagName("properties");
        for (int i = 0; i < propertiesNodes.getLength(); i++) {
            if (!(propertiesNodes.item(i) instanceof org.w3c.dom.Element propertiesElement)) {
                continue;
            }
            var children = propertiesElement.getChildNodes();
            for (int c = 0; c < children.getLength(); c++) {
                if (children.item(c) instanceof org.w3c.dom.Element property) {
                    String value = property.getTextContent();
                    if (value != null && !value.isBlank()) {
                        properties.put(property.getTagName(), value.trim());
                    }
                }
            }
        }
        return properties;
    }

    private static boolean isPlaceholder(String version) {
        return version.startsWith("${") && version.endsWith("}");
    }

    private static String resolvePlaceholder(String placeholder, Map<String, String> properties) {
        String key = placeholder.substring(2, placeholder.length() - 1);
        return properties.get(key);
    }

    private static String childText(org.w3c.dom.Element parent, String tag) {
        var children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof org.w3c.dom.Element element && tag.equals(element.getTagName())) {
                String text = element.getTextContent();
                return text == null ? null : text.trim();
            }
        }
        return null;
    }

    private void setFeatureIfSupported(DocumentBuilderFactory factory, String feature, boolean value) {
        try {
            factory.setFeature(feature, value);
        } catch (javax.xml.parsers.ParserConfigurationException e) {
            // The entity resolver and external access attributes still prevent local/network loading.
            // Feature 252 (site 11, FINEST/FR-002): per-parse XML-hardening probe; log at FINEST.
            LOG.log(java.util.logging.Level.FINEST,
                    "XML parser feature not supported: " + feature, e);
        }
    }

    private void setAttributeIfSupported(DocumentBuilderFactory factory, String attribute, String value) {
        try {
            factory.setAttribute(attribute, value);
        } catch (IllegalArgumentException e) {
            // Older JAXP providers may not expose this attribute.
            // Feature 252 (site 12, FINEST/FR-002): per-parse XML-hardening probe; log at FINEST.
            LOG.log(java.util.logging.Level.FINEST,
                    "XML parser attribute not supported: " + attribute, e);
        }
    }

    static Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, Map<String, Object> details) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(),
                "Inspect project root configuration and retry indexing.", GENERATION, PRODUCER, details);
    }

    static String slash(String path) {
        return path.replace('\\', '/');
    }

    private record DeclaredModules(List<String> modules, List<Diagnostic> diagnostics,
            List<PomVersionTuple> pomEvidence, int declaredModuleElements) {

        /**
         * Feature 349: true when the pom PARSED and declared no modules — a single-module project.
         * An unparseable pom also yields zero modules, and treating that as single-module would
         * attach roots for a project whose descriptor could not be read. A shipped test
         * ({@code diagnosesMalformedPomWithoutSilentlyFallingBack}) caught exactly that.
         */
        boolean parsedWithNoModules() {
            return declaredModuleElements == 0
                    && modules.isEmpty()
                    && diagnostics.stream().noneMatch(diagnostic ->
                            "pom_parse_failed".equals(diagnostic.details().get("reason")));
        }

        private DeclaredModules {
            modules = List.copyOf(modules == null ? List.of() : modules);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
            pomEvidence = List.copyOf(pomEvidence == null ? List.of() : pomEvidence);
        }
    }

    /**
     * Feature 122 (D2): a generic, framework-agnostic version tuple read off a pom Document. Exactly one
     * of {@code exactVersion} / {@code inferredRange} is set (literal vs unresolved placeholder).
     */
    public record PomVersionTuple(String pomPath, String coordinate, String exactVersion, String inferredRange) {
        public PomVersionTuple {
            if (pomPath == null || pomPath.isBlank()) {
                throw new IllegalArgumentException("pomPath is required");
            }
            if (coordinate == null || coordinate.isBlank()) {
                throw new IllegalArgumentException("coordinate is required");
            }
        }
    }

    public record MavenModuleInventory(
            String rootPom,
            List<String> modules,
            List<ProjectProfileRootResolver.ResolvedRoot> roots,
            List<Diagnostic> diagnostics,
            List<PomVersionTuple> pomEvidence
    ) {
        public MavenModuleInventory {
            modules = List.copyOf(modules == null ? List.of() : modules);
            roots = List.copyOf(roots == null ? List.of() : roots);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
            pomEvidence = List.copyOf(pomEvidence == null ? List.of() : pomEvidence);
        }
    }
}
