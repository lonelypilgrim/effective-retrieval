package io.effective.retrieval.plugin.spring;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Range;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.constant.FoldResult;
import io.effective.retrieval.javaparse.constant.JavaConstantTable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Feature 150 (FR-009/FR-010, US3) — emits one {@code spring.endpoint} artifact per handler method on a
 * {@code @Controller}/{@code @RestController}, composed from class-level + method-level
 * {@code @RequestMapping}/{@code @GetMapping}/{@code @PostMapping}/{@code @PutMapping}/{@code @DeleteMapping}/
 * {@code @PatchMapping}, by LITERAL annotation simple-name.
 *
 * <p>Carries {@code httpMethods} (shortcut verb or {@code method=}; empty = unrestricted/all verbs) and
 * {@code urlPatterns} (class path × method paths, {@code {var}}/wildcard/{@code ${...}} kept verbatim, no
 * synthesized context path). One artifact per handler method (multi-url/multi-verb → fields on the single
 * artifact, not new artifacts). A mapping-less method → NO endpoint. Meta-annotations and interface-declared
 * mappings are OUT of v1 (literal simple-names only; must not crash). Carries {@code role.entry}.
 *
 * <p>Feature 517 (plan D7): a mapping path written as a constant folds through the run's shared constant
 * table to the URL a literal would give. A present path that does not fold (any element of an array
 * included) leaves the endpoint with no URL and no class-level path, never a partial or guessed one, and
 * one {@code spring.mapping_path_unresolved} diagnostic per endpoint and level names the operand. Folding
 * reads other project files, so the plugin is recorded as depending on project input when one folds.
 */
public class SpringEndpointArtifactExtractor {

    static final String PRODUCER = "spring-beans";
    static final String KIND = "spring.endpoint";
    static final String DEFAULT_GENERATION = "artifacts-1";

    private static final java.util.Set<String> CONTROLLER_ANNOTATIONS =
            java.util.Set.of("Controller", "RestController");
    // Shortcut mapping annotation simple-name → the HTTP verb it implies.
    private static final Map<String, String> SHORTCUT_VERBS = Map.of(
            "GetMapping", "GET",
            "PostMapping", "POST",
            "PutMapping", "PUT",
            "DeleteMapping", "DELETE",
            "PatchMapping", "PATCH");
    private static final String REQUEST_MAPPING = "RequestMapping";

    static boolean supports(String name) {
        String prefix="org.springframework.web.bind.annotation.";
        if (!name.startsWith(prefix)) return false;
        String simple=name.substring(prefix.length());
        return REQUEST_MAPPING.equals(simple) || SHORTCUT_VERBS.containsKey(simple);
    }

    private final ParserConfiguration parserConfiguration;
    // Feature 241 (T020): the shared per-run ParseService; null on the standalone/test path (then the
    // local JAVA_17 parser is used, preserving fixed-level parity). Sequential coordinator loops make a
    // transient per-run field safe.
    private io.effective.retrieval.javaparse.ParseService parseService;
    // Feature 517: the run's constant folder and diagnostic sink, transient per extract call like the
    // ParseService above. The standalone path folds name-free values only and discards its diagnostics.
    private JavaConstantTable.Folder constants = WITHOUT_TABLE;
    private Consumer<Diagnostic> diagnostics = diagnostic -> { };

    private static final JavaConstantTable.Folder WITHOUT_TABLE =
            (expression, declaringType, file) -> JavaConstantTable.foldWithoutTable(expression, "");

    /**
     * Feature 347 (FR-025a): byte-scan needles are BARE IDENTIFIERS, not {@code @Annotation}
     * spellings. The recogniser below matches an annotation's last name segment, so a
     * fully-qualified usage is recognised while containing no {@code @Name} substring; a needle set
     * spelled with the {@code @} would drop those files silently. Bare identifiers also cover the
     * import line and the legal {@code @ Name} whitespace form. False positives cost one parse and
     * change no output.
     */
    private static final String[] PARSE_NEEDLES = {
            "Controller", "RestController", "RequestMapping",
            "GetMapping", "PostMapping", "PutMapping", "DeleteMapping", "PatchMapping"
    };

    public SpringEndpointArtifactExtractor() {
        this(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
    }

    SpringEndpointArtifactExtractor(ParserConfiguration parserConfiguration) {
        this.parserConfiguration = parserConfiguration;
    }

    public List<Artifact> extract(Path projectRoot, ProjectProfile profile, Predicate<String> accept) {
        return extract(projectRoot, profile, accept, null);
    }

    /**
     * Feature 517: the indexing path. Parsing goes through the run's ParseService, mapping paths fold
     * through the run's shared constant table, and unfoldable paths are reported to {@code context}.
     */
    public List<Artifact> extract(Path projectRoot, ExtractionContext context) {
        this.constants = JavaConstantTable.folder(projectRoot, context);
        this.diagnostics = context::emit;
        try {
            return extract(projectRoot, context.projectProfile(), context::accepts,
                    io.effective.retrieval.javaparse.ParseService.forRun(context));
        } finally {
            this.constants = WITHOUT_TABLE;
            this.diagnostics = diagnostic -> { };
        }
    }

    /** Feature 241 (T020): indexing-path overload that routes parsing through the shared ParseService. */
    public List<Artifact> extract(Path projectRoot, ProjectProfile profile, Predicate<String> accept,
            io.effective.retrieval.javaparse.ParseService parseService) {
        this.parseService = parseService;
        try {
            List<Path> sourceRoots = SpringSourceRoots.resolve(projectRoot, profile);
            String generationId = generationId(profile);
            List<Artifact> endpoints = new ArrayList<>();
            for (Path sourceRoot : sourceRoots) {
                for (Path file : javaFiles(sourceRoot, projectRoot, accept)) {
                    endpoints.addAll(extractFile(projectRoot, file, generationId));
                }
            }
            return endpoints.stream().sorted(Comparator.comparing(Artifact::id)).toList();
        } finally {
            this.parseService = null;
        }
    }

    private List<Artifact> extractFile(Path projectRoot, Path file, String generationId) {
        try {
            if (parseService != null
                    && !io.effective.retrieval.javaparse.SourceNeedles.containsAny(file, parseService.parseMaxFileBytes(), PARSE_NEEDLES)) {
                return List.of();
            }
            CompilationUnit unit;
            if (parseService != null) {
                io.effective.retrieval.javaparse.ParsedUnit parsed = parseService.parse(file);
                // Feature 347 (FR-010): a size refusal is not a parse failure. This extractor already
                // returns empty for BOTH, so the guard changes no behaviour here — it is written so a
                // reader (and the next person to add a diagnostic to this branch) sees that a refusal
                // is a distinct outcome the seam has already reported once.
                if (parsed.skippedTooLarge()) {
                    return List.of();
                }
                if (!parsed.success() || parsed.compilationUnit().isEmpty()) {
                    return List.of();
                }
                unit = parsed.compilationUnit().orElseThrow();
            } else {
                ParseResult<CompilationUnit> result = new JavaParser(parserConfiguration).parse(file);
                if (!result.isSuccessful() || result.getResult().isEmpty()) {
                    return List.of();
                }
                unit = result.getResult().orElseThrow();
            }
            return extractUnit(projectRoot, file, unit, generationId);
        } catch (IOException ex) {
            return List.of();
        } catch (RuntimeException ex) {
            // Interface-declared mappings / unusual AST shapes must NOT crash extraction (I-3).
            return List.of();
        }
    }

    private List<Artifact> extractUnit(Path projectRoot, Path file, CompilationUnit unit, String generationId) {
        String packageName = unit.getPackageDeclaration()
                .map(d -> d.getName().asString()).orElse("");
        List<Artifact> endpoints = new ArrayList<>();
        for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            if (type.isInterface() || type.isAnnotationDeclaration()) {
                continue; // interface-declared mappings OUT of v1 (I-3).
            }
            boolean controller = type.getAnnotations().stream()
                    .anyMatch(a -> CONTROLLER_ANNOTATIONS.contains(a.getName().getIdentifier()));
            if (!controller) {
                continue;
            }
            String typeFqn = qualifiedName(type, packageName);
            Function<Expression, FoldResult> fold = expression -> constants.fold(expression, file);
            ServerMapping classMapping = mapping(type.getAnnotations(), fold);
            String relativePath = relativize(projectRoot, file);
            for (MethodDeclaration method : type.getMethods()) {
                ServerMapping methodMapping = mapping(method.getAnnotations(), fold);
                if (methodMapping == null) {
                    continue; // mapping-less method → NO endpoint (negative case).
                }
                endpoints.add(endpoint(typeFqn, method, classMapping, methodMapping, relativePath, generationId));
            }
        }
        return endpoints;
    }

    private Artifact endpoint(String typeFqn, MethodDeclaration method, ServerMapping classMapping,
            ServerMapping methodMapping, String relativePath, String generationId) {
        // Feature 150 (gate-4 #1): disambiguate overloaded handlers by parameter list, mirroring the
        // java.method:<FQCN>#<m>(<params>) signature format — two same-name mapped overloads MUST yield two
        // distinct spring.endpoint ids (else IndexingCoordinator silently merges duplicate ids).
        String signature = methodSignature(method);
        String id = KIND + ":" + typeFqn + "#" + signature;
        boolean classUnresolved = classMapping != null && classMapping.unresolved();
        if (classUnresolved) {
            diagnostics.accept(unresolved(id, "class", classMapping, relativePath, generationId));
        }
        if (methodMapping.unresolved()) {
            diagnostics.accept(unresolved(id, "method", methodMapping, relativePath, generationId));
        }
        // Feature 517 (D7): an unfoldable path at either level publishes no URL at all, the same shape as
        // a path-less mapping with no class prefix; a URL composed from the other level alone would be a
        // guess.
        boolean unresolved = classUnresolved || methodMapping.unresolved();
        List<String> classPaths = classMapping == null || unresolved ? List.of() : classMapping.mapping().paths();
        List<String> urlPatterns = unresolved ? List.of() : composePaths(classPaths, methodMapping.mapping().paths());
        List<String> httpMethods = methodMapping.mapping().verbs().isEmpty() && classMapping != null
                ? classMapping.mapping().verbs() : methodMapping.mapping().verbs();
        String methodName = method.getNameAsString();
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("httpMethods", httpMethods);
        fields.put("urlPatterns", urlPatterns);
        fields.put("classLevelPath", classPaths.isEmpty() ? "" : String.join(",", classPaths));
        fields.put("handlerType", typeFqn);
        fields.put("handlerMethod", methodName);
        fields.put(io.effective.retrieval.core.api.model.ArchitecturalRole.FIELD,
                io.effective.retrieval.core.api.model.ArchitecturalRole.ENTRY);
        String name = urlPatterns.isEmpty() ? typeFqn + "#" + methodName : String.join(",", urlPatterns);
        String searchable = String.join(" ", id, name, String.join(" ", urlPatterns),
                String.join(" ", httpMethods), typeFqn, methodName);
        Evidence evidence = methodEvidence(method, relativePath);
        return new Artifact(id, KIND, "root", name, typeFqn + "#" + signature,
                "Spring endpoint " + (httpMethods.isEmpty() ? "ALL" : String.join("|", httpMethods))
                        + " " + name, searchable, relativePath, fields, PRODUCER, generationId, List.of(evidence));
    }

    /**
     * Composes class-level paths × method-level paths, retaining literal {var}/wildcard/${...} verbatim.
     *
     * <p>Feature 344 (D4/A4): package-private, not private, so the client-side rendezvous extractor
     * ({@link SpringHttpInvokesLinkExtractor}) composes Feign client paths and normalises recovered client
     * paths with the SAME rules the server side stored {@code urlPatterns} with. Duplicating these three
     * helpers would be two copies of a join rule that must agree — the two-vocabulary defect shape. No body
     * change was made when the visibility widened.
     */
    static List<String> composePaths(List<String> classPaths, List<String> methodPaths) {
        if (classPaths.isEmpty() && methodPaths.isEmpty()) {
            return List.of();
        }
        if (classPaths.isEmpty()) {
            return methodPaths.stream().map(SpringEndpointArtifactExtractor::normalizeLeading).toList();
        }
        if (methodPaths.isEmpty()) {
            return classPaths.stream().map(SpringEndpointArtifactExtractor::normalizeLeading).toList();
        }
        List<String> composed = new ArrayList<>();
        for (String classPath : classPaths) {
            for (String methodPath : methodPaths) {
                String cp = stripTrailingSlash(normalizeLeading(classPath));
                String mp = normalizeLeading(methodPath);
                composed.add(cp + mp);
            }
        }
        return composed;
    }

    /** Feature 344 (D4): package-private for the client-side rendezvous extractor. No body change. */
    static String normalizeLeading(String path) {
        if (path.isEmpty()) {
            return path;
        }
        // Keep placeholder-leading patterns (${...}) verbatim — no synthesized leading slash (FR-009).
        if (path.startsWith("/") || path.startsWith("$")) {
            return path;
        }
        return "/" + path;
    }

    /** Feature 344 (D4): package-private for the client-side rendezvous extractor. No body change. */
    static String stripTrailingSlash(String path) {
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    private Diagnostic unresolved(String artifactId, String level, ServerMapping mapping, String relativePath,
            String generationId) {
        FoldResult refusal = mapping.refusal();
        String expression = mapping.refusedExpression().toString();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("artifactId", artifactId);
        details.put("level", level);
        details.put("expression", expression);
        details.put("operand", refusal.operand());
        details.put("reason", refusal.outcome().reason());
        mapping.refusedExpression().getRange().ifPresent(range -> details.put("line", range.begin.line));
        return new Diagnostic(SpringExtractionDiagnosticCodes.MAPPING_PATH_UNRESOLVED, DiagnosticSeverity.INFO,
                "The " + level + "-level mapping path of " + artifactId + " is not a foldable constant: "
                        + expression + " (" + refusal.outcome().reason() + ": " + refusal.operand()
                        + "); the endpoint is published without a URL.",
                List.of(artifactId), relativePath, List.of(),
                "Write the path as a literal or a static final String constant declared in project source.",
                generationId, PRODUCER, details);
    }

    // ===== annotation parsing (literal simple-names; meta-annotations OUT) =====

    /** The first mapping annotation among {@code annotations}, read for the server side, or null. */
    private static ServerMapping mapping(List<AnnotationExpr> annotations, Function<Expression, FoldResult> fold) {
        for (AnnotationExpr annotation : annotations) {
            ServerMapping parsed = parseMapping(annotation, fold);
            if (parsed != null) {
                return parsed;
            }
        }
        return null;
    }

    /**
     * Feature 517 (D7): the server-side reading of a mapping annotation. Every present {@code value}/
     * {@code path} expression folds through {@code fold}; for an array, every element must fold (FR-002).
     * An absent member or an empty array declares no path, exactly as before. The first expression that
     * does not fold makes the whole mapping unresolved; its verbs are still read.
     */
    static ServerMapping parseMapping(AnnotationExpr annotation, Function<Expression, FoldResult> fold) {
        String simple = annotation.getName().getIdentifier();
        String shortcutVerb = SHORTCUT_VERBS.get(simple);
        boolean isRequestMapping = REQUEST_MAPPING.equals(simple);
        if (shortcutVerb == null && !isRequestMapping) {
            return null;
        }
        List<Expression> pathExpressions = new ArrayList<>();
        List<String> verbs = new ArrayList<>();
        if (shortcutVerb != null) {
            verbs.add(shortcutVerb);
        }
        if (annotation instanceof SingleMemberAnnotationExpr single) {
            pathExpressions.add(single.getMemberValue());
        } else if (annotation instanceof NormalAnnotationExpr normal) {
            for (MemberValuePair pair : normal.getPairs()) {
                String key = pair.getNameAsString();
                if ("value".equals(key) || "path".equals(key)) {
                    pathExpressions.add(pair.getValue());
                } else if ("method".equals(key) && isRequestMapping) {
                    verbs.addAll(requestMethodVerbs(pair.getValue()));
                }
            }
        }
        List<String> paths = new ArrayList<>();
        for (Expression written : pathExpressions) {
            List<Expression> elements = written instanceof ArrayInitializerExpr array
                    ? array.getValues() : List.of(written);
            for (Expression element : elements) {
                FoldResult folded = fold.apply(element).requireText();
                if (!folded.folded()) {
                    return new ServerMapping(new MappingAnnotation(List.of(), verbs), written, folded);
                }
                paths.add(folded.text());
            }
        }
        return new ServerMapping(new MappingAnnotation(paths, verbs), null, null);
    }

    /**
     * The client-side (Feign) reading: literal paths only, as before feature 517 (FR-013). The server side
     * reads through {@link #parseMapping(AnnotationExpr, Function)}.
     *
     * <p>Feature 344 (D4/A4, same rationale as {@link #composePaths}): package-private and static so the
     * client-side rendezvous extractor reads a Feign method's mapping paths with the SAME annotation rules
     * the server side read its own with. Re-implementing "which simple names are mappings, and where the
     * path literals live inside them" would be a second copy of a vocabulary that must agree. No body change
     * was made when the visibility widened; it never used instance state.
     */
    static MappingAnnotation parseMapping(AnnotationExpr annotation) {
        String simple = annotation.getName().getIdentifier();
        String shortcutVerb = SHORTCUT_VERBS.get(simple);
        boolean isRequestMapping = REQUEST_MAPPING.equals(simple);
        if (shortcutVerb == null && !isRequestMapping) {
            return null;
        }
        List<String> paths = new ArrayList<>();
        List<String> verbs = new ArrayList<>();
        if (shortcutVerb != null) {
            verbs.add(shortcutVerb);
        }
        if (annotation instanceof SingleMemberAnnotationExpr single) {
            // @GetMapping("/x") or @RequestMapping("/x") — the single member is value() = path(s).
            paths.addAll(stringValues(single.getMemberValue()));
        } else if (annotation instanceof NormalAnnotationExpr normal) {
            for (MemberValuePair pair : normal.getPairs()) {
                String key = pair.getNameAsString();
                if ("value".equals(key) || "path".equals(key)) {
                    paths.addAll(stringValues(pair.getValue()));
                } else if ("method".equals(key) && isRequestMapping) {
                    verbs.addAll(requestMethodVerbs(pair.getValue()));
                }
            }
        }
        // @GetMapping with no member, or @RequestMapping with no value/path → empty paths (root).
        return new MappingAnnotation(paths, verbs);
    }

    /** Extracts the literal HTTP verb(s) from a {@code method = RequestMethod.X} or {@code {X, Y}}. */
    private static List<String> requestMethodVerbs(Expression expr) {
        List<String> verbs = new ArrayList<>();
        if (expr instanceof ArrayInitializerExpr array) {
            for (Expression element : array.getValues()) {
                addVerb(verbs, element);
            }
        } else {
            addVerb(verbs, expr);
        }
        return verbs;
    }

    private static void addVerb(List<String> verbs, Expression expr) {
        // RequestMethod.GET → take the field name after the last '.'.
        String text = expr.toString();
        int dot = text.lastIndexOf('.');
        String verb = dot < 0 ? text : text.substring(dot + 1);
        verb = verb.trim();
        if (!verb.isEmpty()) {
            verbs.add(verb);
        }
    }

    /** Extracts literal string path(s) from a value/path member (single literal or array literal). */
    private static List<String> stringValues(Expression expr) {
        List<String> values = new ArrayList<>();
        if (expr instanceof StringLiteralExpr literal) {
            values.add(literal.asString());
        } else if (expr instanceof ArrayInitializerExpr array) {
            for (Expression element : array.getValues()) {
                if (element instanceof StringLiteralExpr literal) {
                    values.add(literal.asString());
                }
            }
        }
        return values;
    }

    private Evidence methodEvidence(MethodDeclaration method, String relativePath) {
        Optional<Range> range = method.getRange();
        if (range.isEmpty()) {
            return new Evidence(PRODUCER, relativePath, null, null, "", "Spring endpoint handler method",
                    Confidence.HEURISTIC, EvidencePrecision.FILE_LEVEL);
        }
        return new Evidence(PRODUCER, relativePath, range.get().begin.line, range.get().end.line, "",
                "Spring endpoint handler method", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
    }

    private List<Path> javaFiles(Path root, Path projectRoot, Predicate<String> accept) {
        if (!Files.exists(root)) {
            return List.of();
        }
        try (var stream = Files.walk(root)) {
            return stream.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.toString().contains("/target/"))
                    .filter(p -> accept.test(relativize(projectRoot, p)))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    /**
     * The handler-method signature {@code <name>(<paramType>,<paramType>...)}, mirroring the
     * {@code java.method:<FQCN>#<m>(<params>)} format so overloaded mapped handlers get distinct ids
     * (gate-4 #1). Parameter types use the source type text as written (consistent with java.method).
     */
    private static String methodSignature(MethodDeclaration method) {
        StringBuilder sb = new StringBuilder(method.getNameAsString()).append('(');
        List<String> params = method.getParameters().stream()
                .map(p -> p.getType().asString()).toList();
        sb.append(String.join(",", params));
        return sb.append(')').toString();
    }

    private static String qualifiedName(ClassOrInterfaceDeclaration type, String packageName) {
        List<String> names = new ArrayList<>();
        Node current = type;
        while (current instanceof ClassOrInterfaceDeclaration declaration) {
            names.add(0, declaration.getNameAsString());
            Optional<Node> parent = declaration.getParentNode();
            if (parent.isEmpty() || !(parent.get() instanceof ClassOrInterfaceDeclaration)) {
                break;
            }
            current = parent.get();
        }
        String joined = String.join(".", names);
        return packageName.isBlank() ? joined : packageName + "." + joined;
    }

    private static String relativize(Path projectRoot, Path file) {
        Path absoluteRoot = projectRoot.toAbsolutePath().normalize();
        Path absolutePath = file.toAbsolutePath().normalize();
        if (absolutePath.startsWith(absoluteRoot)) {
            return absoluteRoot.relativize(absolutePath).toString().replace('\\', '/');
        }
        return file.toString().replace('\\', '/');
    }

    private static String generationId(ProjectProfile profile) {
        return profile == null || profile.profileHash() == null || profile.profileHash().isBlank()
                ? DEFAULT_GENERATION : profile.profileHash();
    }

    /**
     * Feature 517 (D7): a server-side mapping. {@code refusal} is null when every present path folded;
     * otherwise it is the first refusal and {@code refusedExpression} the member value it was read from.
     */
    record ServerMapping(MappingAnnotation mapping, Expression refusedExpression, FoldResult refusal) {
        boolean unresolved() {
            return refusal != null;
        }
    }

    /** Feature 344 (D4): package-private alongside {@link #parseMapping}. No body change. */
    record MappingAnnotation(List<String> paths, List<String> verbs) {
        MappingAnnotation {
            paths = List.copyOf(paths == null ? List.of() : paths);
            verbs = List.copyOf(verbs == null ? List.of() : verbs);
        }
    }
}
