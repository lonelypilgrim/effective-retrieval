package io.effective.retrieval.plugin.junit;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Range;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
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
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Feature 067 — emits one {@code test.junit.method} artifact per JUnit test method, using the REAL
 * fully-qualified test class name (package declaration + class name read from the source) and the
 * REAL 1-based line of the method declaration. Generic: NO hardcoded package/class (the prototype
 * stub hardcoded {@code com.example.orders}). Detects {@code @Test} of any visibility (JUnit 5 allows
 * package-private) including {@code @Test(...)} with attributes.
 *
 * <p>Feature 103 — walks the configured {@code java.test} source roots from the project profile
 * (authoritative; replace-not-merge), falling back to the conventional {@code src/test/java} only when
 * none are configured. Mirrors the jpa-hibernate root-resolution pattern, scoped to {@code java.test},
 * so multi-module projects (tests under {@code api/src/test/java}, {@code web/src/test/java}, …) are no
 * longer ignored. Emits coded diagnostics for the fallback, for absent/escaping configured roots, and
 * for the case where configured roots collectively produce zero tests.
 *
 * <p>Feature 219 — extraction now parses each test file with JavaParser (mirroring the production
 * {@code JavaDeclarationArtifactFactory}) instead of the prior regex line-scanner, so each
 * {@code test.junit.method} carries its TRUE {@code begin..end} source span (the scanner collapsed
 * {@code lineEnd} onto the declaration line). {@code lineStart} stays the declaration line (the method
 * name token, excluding annotations) to preserve IDs/links; {@code lineEnd} is the method's closing
 * brace. Top-level eligibility remains unchanged.
 * Nested Jupiter methods retain the runnable top level separately from their dotted declaring type.
 */
public class JUnitTestArtifactExtractor {

    private static final String PRODUCER = "tests-junit";
    private static final String GENERATION_ID = "artifacts-1";
    private static final String FALLBACK_ROOT = "src/test/java";

    /**
     * Feature 219 — JavaParser configuration. Mirrors the production
     * {@code JavaSourceArtifactExtractor} (language level {@code JAVA_17}) so the JUnit extractor parses
     * exactly the syntax the production extractor already handles. Injectable for tests.
     */
    private final ParserConfiguration parserConfiguration;

    /**
     * Feature 241 (T024) — the shared per-run {@link io.effective.retrieval.javaparse.ParseService}, set
     * for the duration of an {@link #extract(Path, ExtractionContext)} call when a context is present, and
     * null on the standalone/test path so we fall back to the local fixed-level {@code JAVA_17} parser
     * (preserving byte-identical parity). Sequential coordinator extraction loops make a transient field
     * safe (no concurrent {@code extract} calls share an instance).
     */
    private io.effective.retrieval.javaparse.ParseService parseService;

    public JUnitTestArtifactExtractor() {
        this(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
    }

    JUnitTestArtifactExtractor(ParserConfiguration parserConfiguration) {
        this.parserConfiguration = parserConfiguration;
    }

    /**
     * SPI entry point. Feature 103: resolves configured {@code java.test} roots from
     * {@code context.projectProfile()} and routes diagnostics through {@code context.emit(...)}.
     * Back-compatible: a null context walks the conventional root with accept-all and no profile.
     */
    public List<Artifact> extract(Path projectRoot, ExtractionContext context) {
        if (projectRoot == null) {
            return List.of();
        }
        // Feature 241 (T024) — route the parse through the shared per-run ParseService when a context is
        // present; null on the standalone/test path keeps the local fixed-level JAVA_17 parser.
        this.parseService = io.effective.retrieval.javaparse.ParseService.forRun(context);
        try {
            ProjectProfile profile = context == null ? null : context.projectProfile();
            Predicate<String> accept = context == null ? relativePath -> true : context::accepts;
            Result result = extractWithDiagnostics(projectRoot, profile, accept);
            if (context != null) {
                result.diagnostics().forEach(context::emit);
            }
            return result.artifacts();
        } finally {
            this.parseService = null;
        }
    }

    /**
     * Feature 103 — testable core: resolves test roots, walks them honoring {@code accept}, and returns
     * artifacts plus diagnostics (fallback / missing-root / configured-roots-empty).
     */
    public Result extractWithDiagnostics(Path projectRoot, ProjectProfile profile, Predicate<String> accept) {
        if (projectRoot == null) {
            return new Result(List.of(), List.of());
        }
        Predicate<String> selector = accept == null ? relativePath -> true : accept;
        String generationId = generationId(profile);
        List<Diagnostic> diagnostics = new ArrayList<>();
        RootResolution resolution = resolveTestRoots(projectRoot, profile, generationId, diagnostics);
        List<Artifact> artifacts = new ArrayList<>();
        // Feature 259 lane (a) — collect the parsed test classes during the SAME walk so the
        // ancestor-resolution pass (inherited @Test / JUnit3 recall) can resolve base classes that live in
        // OTHER files, with no second I/O pass. The direct-@Test emission below is byte-unchanged.
        List<AncestorTestMethodResolver.ParsedClass> parsedClasses = new ArrayList<>();
        for (Path root : resolution.roots()) {
            for (Path file : javaFiles(root, projectRoot, selector)) {
                readFile(projectRoot, file, artifacts, diagnostics, generationId, parsedClasses);
            }
        }
        // Feature 259 lane (a) — additive recall pass: recognize inherited/JUnit3 test classes and mint the
        // missing test.junit.method artifacts attributed to the recognized subclass (HEURISTIC).
        recallInheritedTests(projectRoot, profile, artifacts, diagnostics, parsedClasses, generationId);
        if (resolution.configured() && artifacts.isEmpty()) {
            diagnostics.add(testRootsEmpty(projectRoot, resolution.configuredPaths(), generationId));
        }
        return new Result(List.copyOf(artifacts), List.copyOf(diagnostics));
    }

    private RootResolution resolveTestRoots(Path projectRoot, ProjectProfile profile, String generationId,
            List<Diagnostic> diagnostics) {
        List<ProjectProfileRootResolver.ResolvedRoot> configured =
                ProjectProfileRootResolver.resolve(profile, ProjectProfileRootKinds.JAVA_TEST);
        if (configured.isEmpty()) {
            diagnostics.add(sourceRootFallback(projectRoot, generationId));
            Path fallback = projectRoot.resolve(FALLBACK_ROOT);
            List<Path> roots = Files.isDirectory(fallback) ? List.of(fallback) : List.of();
            return new RootResolution(roots, false, List.of());
        }
        List<Path> roots = new ArrayList<>();
        List<String> configuredPaths = new ArrayList<>();
        for (ProjectProfileRootResolver.ResolvedRoot root : configured) {
            configuredPaths.add(root.path());
            Path resolved = projectRoot.resolve(root.path()).normalize();
            if (!resolved.startsWith(projectRoot)) {
                diagnostics.add(sourceRootMissing(projectRoot, root.path(),
                        "Configured java.test root escapes project root", generationId));
                continue;
            }
            if (!Files.isDirectory(resolved)) {
                diagnostics.add(sourceRootMissing(projectRoot, root.path(),
                        "Configured java.test root does not exist", generationId));
                continue;
            }
            roots.add(resolved);
        }
        return new RootResolution(List.copyOf(roots), true, List.copyOf(configuredPaths));
    }

    private List<Path> javaFiles(Path root, Path projectRoot, Predicate<String> accept) {
        try (var stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .filter(path -> accept.test(projectRoot.relativize(path).toString()))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private Diagnostic sourceRootFallback(Path projectRoot, String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", FALLBACK_ROOT);
        details.put("rootKind", ProjectProfileRootKinds.JAVA_TEST.name());
        return new Diagnostic(JUnitExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK, DiagnosticSeverity.WARN,
                "No java.test source roots configured; using Maven test fallback " + FALLBACK_ROOT + ".",
                List.of(), projectRoot.toString(), List.of(),
                "Configure projectProfile.sourceRoots.java.test to index module test roots.",
                generationId, PRODUCER, Map.copyOf(details));
    }

    private Diagnostic sourceRootMissing(Path projectRoot, String path, String message, String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", path);
        details.put("rootKind", ProjectProfileRootKinds.JAVA_TEST.name());
        return new Diagnostic(JUnitExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, DiagnosticSeverity.WARN,
                message + ": " + path, List.of(), projectRoot.resolve(path).toString(), List.of(),
                "Use a project-relative java.test root that exists.", generationId, PRODUCER,
                Map.copyOf(details));
    }

    private Diagnostic testRootsEmpty(Path projectRoot, List<String> roots, String generationId) {
        return new Diagnostic(JUnitExtractionDiagnosticCodes.TEST_ROOTS_EMPTY, DiagnosticSeverity.WARN,
                "Configured java.test roots produced no JUnit test artifacts: " + roots, List.of(),
                projectRoot.toString(), List.of(),
                "Check that projectProfile.sourceRoots.java.test points at directories containing @Test methods.",
                generationId, PRODUCER, Map.of("roots", List.copyOf(roots)));
    }

    private static String generationId(ProjectProfile profile) {
        return profile == null || profile.profileHash() == null || profile.profileHash().isBlank()
                ? GENERATION_ID : profile.profileHash();
    }

    /**
     * Feature 219 — parse the file with JavaParser and emit one {@code test.junit.method} per
     * {@code @Test}-annotated method in document order, each carrying a true {@code begin..end} span. An
     * unparseable file emits a coded diagnostic and is skipped (other files still produce artifacts).
     */
    private void readFile(Path projectRoot, Path file, List<Artifact> artifacts,
            List<Diagnostic> diagnostics, String generationId,
            List<AncestorTestMethodResolver.ParsedClass> parsedClasses) {
        String relativePath = projectRoot.relativize(file).toString();
        CompilationUnit cu;
        if (parseService != null) {
            // Feature 241 (T024) — shared per-run ParseService path. Reproduces the local-parser failure
            // handling exactly: read failure -> "read failed"; parse failure / no CompilationUnit ->
            // "syntax error".
            io.effective.retrieval.javaparse.ParsedUnit unit;
            try {
                unit = parseService.parse(file);
            } catch (IOException ex) {
                diagnostics.add(parseFailed(projectRoot, relativePath, "read failed", generationId));
                return;
            }
            // Feature 347 (FR-010): a size refusal is not a syntax error. JUnit is deliberately NOT
            // needled (FR-027 — JUnit 3 TestCase subclasses and inherited tests carry no in-file
            // annotation), but it consumes the same parse seam and must report refusals the same way:
            // it does not, because the seam already did, once, for the whole run.
            if (unit.skippedTooLarge()) {
                return;
            }
            if (!unit.success() || unit.compilationUnit().isEmpty()) {
                diagnostics.add(parseFailed(projectRoot, relativePath, "syntax error", generationId));
                return;
            }
            cu = unit.compilationUnit().orElseThrow();
        } else {
            ParseResult<CompilationUnit> parsed;
            try {
                parsed = new JavaParser(parserConfiguration).parse(file);
            } catch (IOException ex) {
                diagnostics.add(parseFailed(projectRoot, relativePath, "read failed", generationId));
                return;
            }
            Optional<CompilationUnit> unit = parsed.getResult();
            if (!parsed.isSuccessful() || unit.isEmpty()) {
                diagnostics.add(parseFailed(projectRoot, relativePath, "syntax error", generationId));
                return;
            }
            cu = unit.get();
        }
        String packageName = cu.getPackageDeclaration().map(declaration -> declaration.getNameAsString())
                .orElse("");
        var imports = new LinkedHashMap<String, String>();
        cu.getImports().stream().filter(i -> !i.isAsterisk()).forEach(i -> imports.merge(
                i.getName().getIdentifier(), i.isStatic() ? "" : i.getNameAsString(), (a, b) -> ""));
        cu.getTypes().forEach(type -> imports.put(type.getNameAsString(), ""));
        for (var top : cu.getTypes()) {
            String fqn = packageName.isEmpty() ? top.getNameAsString() : packageName + "." + top.getNameAsString();
            for (var method : top.findAll(MethodDeclaration.class)) {
                if (!(method.getParentNode().orElse(null) instanceof TypeDeclaration<?> owner)) continue;
                String declaring = owner == top ? (isTestMethod(method) ? fqn : null)
                        : nestedOwner(method, owner, top, fqn, imports);
                if (declaring != null) {
                    artifacts.add(testMethod(declaring, fqn, method, relativePath, diagnostics, projectRoot, generationId));
                }
            }
        }
        // Feature 259 lane (a) — record one ParsedClass per top-level class declaration so the recall pass
        // can resolve extends chains across files. DOES NOT change the direct-@Test emission above.
        collectParsedClasses(cu, packageName, relativePath, parsedClasses);
    }

    /**
     * Feature 259 lane (a) — build {@link AncestorTestMethodResolver.ParsedClass} records for every
     * top-level class declaration in {@code cu}: its FQN, package, direct superclass (best-effort name),
     * and methods (with the {@code @Test} flag and the JUnit3 {@code public void testXxx()} shape). Only
     * top-level classes participate in inherited recall.
     */
    private static void collectParsedClasses(CompilationUnit cu, String packageName, String relativePath,
            List<AncestorTestMethodResolver.ParsedClass> out) {
        for (TypeDeclaration<?> type : cu.getTypes()) {
            if (!(type instanceof com.github.javaparser.ast.body.ClassOrInterfaceDeclaration declaration)
                    || declaration.isInterface()) {
                continue;
            }
            String className = declaration.getNameAsString();
            String fqn = packageName.isEmpty() ? className : packageName + "." + className;
            String superName = declaration.getExtendedTypes().isEmpty()
                    ? null : declaration.getExtendedTypes().get(0).getNameWithScope();
            List<AncestorTestMethodResolver.ParsedMethod> methods = new ArrayList<>();
            for (MethodDeclaration method : declaration.getMethods()) {
                methods.add(new AncestorTestMethodResolver.ParsedMethod(method.getNameAsString(),
                        isTestMethod(method), isJunit3TestMethod(method), method));
            }
            out.add(new AncestorTestMethodResolver.ParsedClass(fqn, packageName, superName, true,
                    relativePath, methods));
        }
    }

    /**
     * Feature 259 lane (a) — JUnit3 convention: a {@code public void testXxx()} method with no
     * parameters. (Only counted when the class transitively extends a JUnit3 {@code TestCase}; the
     * resolver applies that gate.)
     */
    private static boolean isJunit3TestMethod(MethodDeclaration method) {
        if (!method.getNameAsString().startsWith("test") || method.getNameAsString().length() <= 4) {
            return false;
        }
        return method.isPublic()
                && method.getParameters().isEmpty()
                && method.getType().isVoidType();
    }

    /**
     * Feature 259 lane (a) — additive recall pass. For each parsed test-root class whose simple name
     * matches a configured test-base suffix, run the bounded ancestor walk; when it is a recognized test
     * class (≥1 inherited @Test OR a JUnit3 testXxx in a TestCase subclass), mint the
     * {@code test.junit.method} artifacts the direct pass missed, attributed to the SUBCLASS (HEURISTIC).
     * Emits {@code tests.recall_incomplete} when a test-shaped class had an unresolved ancestor (FR-006).
     */
    private void recallInheritedTests(Path projectRoot, ProjectProfile profile, List<Artifact> artifacts,
            List<Diagnostic> diagnostics, List<AncestorTestMethodResolver.ParsedClass> parsedClasses,
            String generationId) {
        if (parsedClasses.isEmpty()) {
            return;
        }
        TestBaseClassPredicate predicate = TestBaseClassPredicate.fromProfile(profile);
        AncestorTestMethodResolver resolver = new AncestorTestMethodResolver(parsedClasses, predicate);
        java.util.Set<String> existingIds = new java.util.HashSet<>();
        for (Artifact artifact : artifacts) {
            existingIds.add(artifact.id());
        }
        boolean signalEmitted = false;
        for (AncestorTestMethodResolver.ParsedClass subject : parsedClasses) {
            String simple = TestBaseClassPredicate.simpleName(subject.fqn());
            if (!predicate.nameMatchesTestBase(simple)) {
                continue;
            }
            AncestorTestMethodResolver.Recognition recognition = resolver.recognize(subject);
            if (recognition.hadUnresolvedTestShape() && !signalEmitted) {
                diagnostics.add(recallIncomplete(projectRoot, subject, generationId));
                signalEmitted = true;
            }
            if (!recognition.isRecognizedTestClass()) {
                continue;
            }
            for (AncestorTestMethodResolver.RecognizedMethod recognized : recognition.methods()) {
                String id = ArtifactIds.junitMethod(subject.fqn(), recognized.method().name());
                if (!existingIds.add(id)) {
                    continue; // already minted by the direct path (byte-parity) or a prior recognized method.
                }
                artifacts.add(inheritedTestMethod(subject, recognized, generationId));
            }
        }
    }

    private Artifact inheritedTestMethod(AncestorTestMethodResolver.ParsedClass subject,
            AncestorTestMethodResolver.RecognizedMethod recognized, String generationId) {
        String methodName = recognized.method().name();
        String fqn = subject.fqn();
        String qualifiedName = fqn + "#" + methodName;
        Integer line = recognized.method().declaration().getName().getBegin()
                .map(position -> position.line).orElse(null);
        String reason = recognized.kind() == AncestorTestMethodResolver.Kind.JUNIT3
                ? "JUnit3 test method (TestCase subclass) attributed to subclass"
                : (recognized.origin() == AncestorTestMethodResolver.Origin.INHERITED
                        ? "Inherited @Test method attributed to subclass"
                        : "Recognized test method attributed to subclass");
        // The evidence path points at the declaring class's source (where the method actually lives) so the
        // 1-based line is meaningful; the artifact's sourceLocation stays the subclass file.
        String declPath = recognized.declaringClass().relativePath();
        Evidence evidence = new Evidence(PRODUCER, declPath, line, line, methodName, reason,
                Confidence.HEURISTIC, EvidencePrecision.PARTIAL_LINE);
        return new Artifact(ArtifactIds.junitMethod(fqn, methodName), "test.junit.method", "root",
                methodName, qualifiedName, "JUnit test " + qualifiedName,
                methodName + " " + qualifiedName, subject.relativePath(),
                Map.of("testClass", fqn), PRODUCER, GENERATION_ID, List.of(evidence));
    }

    private Diagnostic recallIncomplete(Path projectRoot,
            AncestorTestMethodResolver.ParsedClass subject, String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("class", subject.fqn());
        details.put("path", subject.relativePath());
        return new Diagnostic(JUnitExtractionDiagnosticCodes.RECALL_INCOMPLETE, DiagnosticSeverity.INFO,
                "Test-shaped class with an unresolved base class; some test→code links may be missing: "
                        + subject.fqn(),
                List.of(), projectRoot.resolve(subject.relativePath()).toString(), List.of(),
                "Index the base class's source root so inherited test methods can be attributed.",
                generationId, PRODUCER, Map.copyOf(details));
    }

    /**
     * Feature 219 — true to the prior regex (`^@(?:[\w.]+\.)?Test\b`): an annotation whose LAST name
     * segment is exactly {@code Test} (case-sensitive). Matches {@code @Test}, {@code @Test(...)}, and
     * {@code @org.junit.jupiter.api.Test}; excludes {@code @TestFactory}/{@code @TestTemplate}/
     * {@code @ParameterizedTest}/{@code @RepeatedTest}.
     */
    private static boolean isTestMethod(MethodDeclaration method) {
        for (AnnotationExpr annotation : method.getAnnotations()) {
            String name = annotation.getNameAsString();
            int dot = name.lastIndexOf('.');
            String last = dot < 0 ? name : name.substring(dot + 1);
            if (last.equals("Test")) {
                return true;
            }
        }
        return false;
    }

    private static boolean annotated(BodyDeclaration<?> node, String expected, Map<String, String> imports) {
        return node.getAnnotations().stream().map(AnnotationExpr::getNameAsString)
                .anyMatch(name -> {
                    if (!expected.equals(name)) return expected.equals(imports.get(name))
                            && annotationVisible(node, name, false);
                    String prefix = name.substring(0, name.indexOf('.'));
                    return !imports.containsKey(prefix) && annotationVisible(node, prefix, true);
                });
    }

    private static boolean annotationVisible(BodyDeclaration<?> node, String name, boolean qualified) {
        if (node instanceof MethodDeclaration method
                && method.getTypeParameters().stream().anyMatch(p -> p.getNameAsString().equals(name))) return false;
        // A class annotation is in the parent's scope. Inherited member types cannot be ruled out here.
        var scope = node.getParentNode().orElse(null);
        while (scope instanceof ClassOrInterfaceDeclaration type) {
            if (!qualified && (!type.getExtendedTypes().isEmpty() || !type.getImplementedTypes().isEmpty())
                    || qualified && io.effective.retrieval.javaparse.JavaAnnotationScope.inheritedPrefix(type, name)
                    || type.getTypeParameters().stream().anyMatch(p -> p.getNameAsString().equals(name))
                    || type.getMembers().stream().anyMatch(m -> m instanceof TypeDeclaration<?> t
                            && t.getNameAsString().equals(name))) return false;
            scope = type.getParentNode().orElse(null);
        }
        return scope instanceof CompilationUnit;
    }

    private static String nestedOwner(MethodDeclaration method, TypeDeclaration<?> owner,
            TypeDeclaration<?> top, String fqn, Map<String, String> imports) {
        if (method.isPrivate() || method.isStatic() || !method.getType().isVoidType() || method.getBody().isEmpty()
                || !(top instanceof ClassOrInterfaceDeclaration outer) || outer.isInterface()
                || !(annotated(method, "org.junit.jupiter.api.Test", imports)
                    || annotated(method, "org.junit.jupiter.params.ParameterizedTest", imports))
                || owner.getMethodsByName(method.getNameAsString()).size() != 1) return null;
        var names = new java.util.ArrayDeque<String>();
        while (owner != top) {
            if (names.size() == 16 || !(owner instanceof ClassOrInterfaceDeclaration member)
                    || member.isInterface() || member.isStatic() || member.isPrivate() || member.isAbstract()
                    || !annotated(member, "org.junit.jupiter.api.Nested", imports)
                    || !(member.getParentNode().orElse(null) instanceof TypeDeclaration<?> parent)) return null;
            names.addFirst(member.getNameAsString());
            owner = parent;
        }
        return fqn + "." + String.join(".", names);
    }

    private Artifact testMethod(String fqn, String runnable, MethodDeclaration method, String relativePath,
            List<Diagnostic> diagnostics, Path projectRoot, String generationId) {
        String name = method.getNameAsString();
        String qualifiedName = fqn + "#" + name;
        // lineStart = the method NAME token's line (excludes annotations — preserves the prior contract);
        // lineEnd = the method's range end (the closing brace) — the Feature 219 fix.
        Optional<Integer> declarationLine = method.getName().getBegin().map(position -> position.line);
        Optional<Range> range = method.getRange();
        Evidence evidence;
        if (declarationLine.isPresent() && range.isPresent()) {
            evidence = new Evidence(PRODUCER, relativePath, declarationLine.get(), range.get().end.line,
                    name, "JUnit test method", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
        } else {
            diagnostics.add(reducedPrecision(projectRoot, relativePath, name, generationId));
            evidence = new Evidence(PRODUCER, relativePath, null, null, name,
                    "JUnit test method (reduced evidence precision)", Confidence.HEURISTIC,
                    EvidencePrecision.FILE_LEVEL);
        }
        return new Artifact(ArtifactIds.junitMethod(fqn, name), "test.junit.method", "root",
                name, qualifiedName, "JUnit test " + qualifiedName,
                name + " " + qualifiedName, relativePath,
                fqn.equals(runnable) ? Map.of("testClass", fqn) : Map.of("testClass", runnable, "declaringType", fqn),
                PRODUCER, GENERATION_ID, List.of(evidence));
    }

    private Diagnostic parseFailed(Path projectRoot, String relativePath, String detail,
            String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", relativePath);
        return new Diagnostic(JUnitExtractionDiagnosticCodes.PARSE_FAILED, DiagnosticSeverity.WARN,
                "Could not parse JUnit test source (" + detail + "): " + relativePath, List.of(),
                projectRoot.resolve(relativePath).toString(), List.of(),
                "Ensure the file is valid Java at the configured language level.", generationId, PRODUCER,
                Map.copyOf(details));
    }

    private Diagnostic reducedPrecision(Path projectRoot, String relativePath, String method,
            String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", relativePath);
        details.put("method", method);
        return new Diagnostic(JUnitExtractionDiagnosticCodes.PARSE_FAILED, DiagnosticSeverity.WARN,
                "JUnit test method without a resolvable source range: " + method + " in " + relativePath,
                List.of(), projectRoot.resolve(relativePath).toString(), List.of(),
                "Reduced-precision evidence emitted (no line bounds).", generationId, PRODUCER,
                Map.copyOf(details));
    }

    /** Feature 103 — artifacts plus the diagnostics emitted while resolving/walking test roots. */
    public record Result(List<Artifact> artifacts, List<Diagnostic> diagnostics) {
        public Result {
            artifacts = List.copyOf(artifacts == null ? List.of() : artifacts);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        }
    }

    private record RootResolution(List<Path> roots, boolean configured, List<String> configuredPaths) {
    }
}
