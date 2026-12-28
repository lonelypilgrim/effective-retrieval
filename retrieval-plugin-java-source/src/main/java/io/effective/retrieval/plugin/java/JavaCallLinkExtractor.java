package io.effective.retrieval.plugin.java;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.expr.ThisExpr;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Optional;

public class JavaCallLinkExtractor implements LinkExtractor {
    private static final String PRODUCER = "java-source";
    private static final String DEFAULT_GENERATION = "graph-1";
    private static final int FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT = 10;
    // Feature 210 (research.md Decision 4): the bounded method-chain receiver recursion depth. A chain
    // deeper than this falls back to the existing uncertainty diagnostic (no fabrication). Internal only —
    // not part of any artifact/link/MCP/CLI contract.
    private static final int MAX_CHAIN_DEPTH = 4;

    private final JavaSourceRootResolver rootResolver;
    private final ParserConfiguration parserConfiguration;
    private final JavaCallEvidenceFactory evidenceFactory;

    public JavaCallLinkExtractor() {
        this(new JavaSourceRootResolver(), new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17), new JavaCallEvidenceFactory());
    }

    JavaCallLinkExtractor(
            JavaSourceRootResolver rootResolver,
            ParserConfiguration parserConfiguration,
            JavaCallEvidenceFactory evidenceFactory
    ) {
        this.rootResolver = rootResolver;
        this.parserConfiguration = parserConfiguration;
        this.evidenceFactory = evidenceFactory;
    }

    /**
     * Feature 163 (FR-004/FR-010, D1/D4): the per-EXTRACTOR bounded-relink marker. The call extractor
     * is the ONLY java-source extractor that re-parses the tree and is resolution-aware, so it opts in —
     * UNLESS the 089 {@code symbolSolver} lane is enabled, which resolves through the type HIERARCHY (a
     * call's declaring type can be a supertype in another file), an input the resolution-key closure does
     * not cover. With symbolSolver on it returns {@code false}, forcing re-link-all for this run.
     */
    @Override
    public boolean boundedRelinkSafe(LinkContext context) {
        // Feature 241 (T043): the canonical java-parse.enrichers.symbolSolver wins; legacy
        // java-source.symbolSolver is honored when the new key is absent.
        return !SymbolSolverActivation.resolve(context.projectProfile(), diagnostic -> { });
    }

    /**
     * Feature 332 (ROADMAP #151, FR-001/D2): the link types this extractor owns when bounded.
     *
     * <p>Every link it emits is built by {@link JavaCallEvidenceFactory#link}, which is its only
     * {@code Link} constructor and stamps {@link JavaCallEvidenceFactory#LINK_TYPE} into both the id
     * and the type — so this set is exactly that one type. It references the CONSTANT rather than
     * restating {@code "calls"}: a restated literal could drift from the emitter, and the drift would
     * be silent link loss, which is the defect this declaration exists to prevent.
     */
    @Override
    public Set<String> boundedOwnedLinkTypes(LinkContext context) {
        return Set.of(JavaCallEvidenceFactory.LINK_TYPE);
    }

    @Override
    public List<Link> extract(LinkContext context) {
        ProjectProfile profile = context.projectProfile();
        Path projectRoot = profile.projectRoot();
        String generationId = profile.profileHash() == null || profile.profileHash().isBlank()
                ? DEFAULT_GENERATION : profile.profileHash();
        JavaSourceRootResolver.JavaSourceRootResolution roots = rootResolver.resolve(projectRoot, profile);
        roots.diagnostics().forEach(context::emit);
        context.budgetDiagnostics(JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK,
                FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT);
        context.budgetDiagnostics(JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE,
                FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT);
        // Feature 084: budget the honesty diagnostics that replace the former silent receiver drop.
        context.budgetDiagnostics(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED,
                FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT);
        context.budgetDiagnostics(JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET,
                FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT);
        JavaCallProjectIndex index = JavaCallProjectIndex.from(context.artifacts());
        JavaCallResolver resolver = new JavaCallResolver(index);
        // Feature 242: register budgets for the high-cardinality call-precision diagnostics BEFORE the file
        // loop, then build the ASM enricher (reusing the per-run index built during artifact extraction) and
        // the ranked retargeter. asm=off / no-bytecode ⇒ empty index ⇒ resolveCallSite empty ⇒ no retarget
        // (FR-015 gating for free).
        context.budgetDiagnostics(io.effective.retrieval.javaparse.JavaParseDiagnosticCodes.CALL_AMBIGUOUS,
                FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT);
        context.budgetDiagnostics(
                io.effective.retrieval.javaparse.JavaParseDiagnosticCodes.CALL_BYTECODE_SKIPPED,
                FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT);
        context.budgetDiagnostics(JavaExtractionDiagnosticCodes.CALL_RETARGETED, FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT);
        context.budgetDiagnostics(JavaExtractionDiagnosticCodes.CALL_UNMAPPED_TARGET,
                FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT);
        context.budgetDiagnostics(JavaExtractionDiagnosticCodes.CALL_MISSING_FROM_GRAPH,
                FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT);
        // Feature 243: budget the high-cardinality minted-edge audit diagnostic.
        context.budgetDiagnostics(JavaExtractionDiagnosticCodes.CALL_MINTED, FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT);
        // Feature 244: budget the broad-enumeration minted-edge audit diagnostic.
        context.budgetDiagnostics(JavaExtractionDiagnosticCodes.CALL_MINTED_BROAD, FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT);
        // Feature 245: budget the method-reference minted-edge audit diagnostic.
        context.budgetDiagnostics(JavaExtractionDiagnosticCodes.CALL_MINTED_METHODREF, FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT);
        // Feature 246: budget the lambda-body minted-edge audit diagnostic.
        context.budgetDiagnostics(JavaExtractionDiagnosticCodes.CALL_MINTED_LAMBDA, FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT);
        // The artifact extractor owns the ASM activation diagnostics (asm.enabled/skipped/stale). The call
        // lane reuses the cached index, so its enricher sink forwards ONLY the call-runtime diagnostics
        // (java.parse.call.*) and drops the asm.* build diagnostics to avoid double-emission.
        java.util.function.Consumer<Diagnostic> callSink = diagnostic -> {
            if (diagnostic.code().startsWith("java.parse.call.")) {
                context.emitBudgeted(diagnostic);
            }
        };
        io.effective.retrieval.javaparse.spi.EnricherContext enricherContext =
                new io.effective.retrieval.javaparse.spi.EnricherContext(projectRoot, profile,
                        context.parseRunState(), callSink);
        io.effective.retrieval.javaparse.JavaParseSettings parseSettings =
                io.effective.retrieval.javaparse.JavaParseSettings.from(profile, d -> { });
        CallSiteRetargeter retargeter = new CallSiteRetargeter(
                io.effective.retrieval.javaparse.enrich.AsmBytecodeEnricher.forRun(enricherContext, parseSettings),
                index);
        // Feature 089: opt-in (default-OFF) symbol-solver lane. When OFF, none of this affects the
        // hand-rolled path below (byte-identical behavior).
        // Feature 241 (T043): the gate is the two-key precedence — canonical java-parse.enrichers.
        // symbolSolver wins; legacy java-source.symbolSolver is honored when the new key is absent. The
        // legacy settings object is still read for the lane's resolveDependencyJars knob.
        JavaSourceSettings settings = JavaSourceSettings.from(profile, context::emit);
        boolean symbolSolverEnabled = SymbolSolverActivation.resolve(profile, context::emit);
        SymbolSolverLane lane = symbolSolverEnabled
                ? buildSymbolSolverLane(index, roots, settings, projectRoot, parseSettings, generationId, context)
                : null;
        // Feature 241 (T019): the heuristic lane parses through the shared per-run ParseService (resolved
        // level + single-parse cache). The opt-in symbol-solver lane keeps its OWN resolution-aware
        // configuration (it must, to resolve symbols) and is left unchanged.
        io.effective.retrieval.javaparse.ParseService parseService =
                io.effective.retrieval.javaparse.ParseService.forRun(context);
        List<Link> links = new ArrayList<>();
        for (JavaSourceRootResolver.JavaSourceRoot sourceRoot : roots.roots()) {
            for (Path file : javaFiles(sourceRoot.path(), roots.projectRoot(), context, generationId)) {
                if (lane != null) {
                    extractFileWithSymbolSolver(roots.projectRoot(), file, context, lane, links, generationId);
                } else {
                    extractFile(roots.projectRoot(), sourceRoot, file, context, resolver, links, generationId,
                            parseService, retargeter);
                }
            }
        }
        context.flushDiagnosticBudgets();
        return links.stream().sorted(Comparator.comparing(Link::id)).toList();
    }

    public List<Link> extract(List<Artifact> artifacts, Path projectRoot) {
        ProjectProfile profile = new ProjectProfile("legacy", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), DEFAULT_GENERATION);
        LinkContext context = new LinkContext(profile, query -> null, artifacts, null);
        return extract(context);
    }

    private void extractFile(
            Path projectRoot,
            JavaSourceRootResolver.JavaSourceRoot sourceRoot,
            Path file,
            LinkContext context,
            JavaCallResolver resolver,
            List<Link> links,
            String generationId,
            io.effective.retrieval.javaparse.ParseService parseService,
            CallSiteRetargeter retargeter
    ) {
        try {
            CompilationUnit unit;
            if (parseService != null) {
                io.effective.retrieval.javaparse.ParsedUnit parsed = parseService.parse(file);
                // Feature 347 (FR-010): a size refusal is neither success nor a syntax
                // error. The seam has already reported it once for the whole run; saying
                // "fix Java syntax errors" here would call a healthy corpus broken.
                if (parsed.skippedTooLarge()) {
                    return;
                }
                if (!parsed.success() || parsed.compilationUnit().isEmpty()) {
                    context.emit(diagnostic(JavaExtractionDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                            "Unable to parse Java source file: " + JavaSourceRootResolver.relativize(projectRoot, file),
                            projectRoot, file, "Fix Java syntax errors or exclude this source file.", generationId,
                            Map.of("problems", parsed.problems().stream().map(Object::toString).toList())));
                    return;
                }
                unit = parsed.compilationUnit().orElseThrow();
            } else {
                ParseResult<CompilationUnit> result = new JavaParser(parserConfiguration).parse(file);
                if (!result.isSuccessful() || result.getResult().isEmpty()) {
                    context.emit(diagnostic(JavaExtractionDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                            "Unable to parse Java source file: " + JavaSourceRootResolver.relativize(projectRoot, file),
                            projectRoot, file, "Fix Java syntax errors or exclude this source file.", generationId,
                            Map.of("problems", result.getProblems().stream().map(Object::toString).toList())));
                    return;
                }
                unit = result.getResult().orElseThrow();
            }
            String packageName = unit.getPackageDeclaration().map(declaration -> declaration.getName().asString()).orElse("");
            JavaCallResolver.FileContext fileContext = JavaCallResolver.fileContext(packageName, unit.getImports());
            String sourcePath = JavaCallEvidenceFactory.sourcePath(projectRoot, file);
            // Feature 163 (FR-011/FR-012): accumulate EVERY resolution-key probe (hit or miss) this file's
            // calls issue, then emit the per-file set to core so it can build the resolution-key reverse
            // index. Captured on the full re-link-all pass (the bounded pass re-parses only the closure).
            java.util.Set<String> consultedKeys = new java.util.TreeSet<>();
            // Feature 244: the per-file consumed-node + emitted-target ledger the heuristic/242/243 lanes populate,
            // consumed by the broad post-pass below.
            BroadLedger ledger = new BroadLedger();
            for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
                resolveMethodCall(call, fileContext, sourcePath, resolver, links, generationId, context,
                        consultedKeys::add, retargeter, ledger);
            }
            for (ObjectCreationExpr call : unit.findAll(ObjectCreationExpr.class)) {
                resolveConstructorCall(call, fileContext, sourcePath, resolver, links, generationId, context,
                        consultedKeys::add, retargeter, ledger);
            }
            context.recordResolutionKeys(sourcePath, consultedKeys);
            // Feature 244 (FR-003): broad per-caller bytecode-enumeration mint pass — mints AST-anchored project-local
            // calls edges the heuristic/242/243 missed, after the per-expression lanes have populated the ledger.
            if (retargeter != null) {
                broadMintPass(unit, fileContext, sourcePath, links, ledger, retargeter, generationId, context);
                // Feature 245 (FR-006): method-reference mint pass — shares the SAME ledger so its per-caller
                // dedup diff sees the 243/244 mints. Runs after broadMintPass (sibling call, same file).
                methodReferenceMintPass(unit, fileContext, sourcePath, links, ledger, retargeter, generationId,
                        context);
                // Feature 246 (FR-004): lambda-body mint pass — shares the SAME ledger (so its dedup diff sees
                // the 243/244/245 mints) but uses a SEPARATE lambda-body consumed-node set. MUST REMAIN LAST:
                // recordLambdaEmit adds targets to the shared emittedTargetsByCaller, which is safe only because
                // no later pass reads it; a new pass added after this one must not depend on that set.
                lambdaBodyMintPass(unit, fileContext, sourcePath, links, ledger, retargeter, generationId,
                        context);
            }
        } catch (IOException ex) {
            context.emit(diagnostic(JavaExtractionDiagnosticCodes.READ_FAILURE, DiagnosticSeverity.WARN,
                    "Unable to read Java source file: " + JavaSourceRootResolver.relativize(projectRoot, file),
                    projectRoot, file, "Check file permissions and retry.", generationId,
                    Map.of("exception", ex.getClass().getName(), "message", ex.getMessage() == null ? "" : ex.getMessage())));
        } catch (RuntimeException ex) {
            context.emit(diagnostic(JavaExtractionDiagnosticCodes.TRAVERSAL_FAILURE, DiagnosticSeverity.WARN,
                    "Unable to extract Java calls from " + JavaSourceRootResolver.relativize(projectRoot, file),
                    projectRoot, file, "Inspect the source file and report unsupported Java syntax if reproducible.",
                    generationId, Map.of("exception", ex.getClass().getName(),
                    "message", ex.getMessage() == null ? "" : ex.getMessage())));
        }
    }

    // ---- Feature 089: symbol-solver lane (opt-in, default-OFF) ----------------------------------

    private SymbolSolverLane buildSymbolSolverLane(
            JavaCallProjectIndex index,
            JavaSourceRootResolver.JavaSourceRootResolution roots,
            JavaSourceSettings settings,
            Path projectRoot,
            io.effective.retrieval.javaparse.JavaParseSettings parseSettings,
            String generationId,
            LinkContext context
    ) {
        List<Path> sourceRoots = roots.roots().stream().map(JavaSourceRootResolver.JavaSourceRoot::path).toList();
        List<Path> dependencyJars = settings.resolveDependencyJars()
                ? discoverDependencyJars(roots.projectRoot())
                : List.of();
        // Feature 260 (FR-006): filter the symbol-solver lane's dependency jars through the SAME shared
        // ExternalRootGuard the ASM lane uses, BEFORE any JarTypeSolver opens them. The symbol-solver lane
        // does NOT emit its own external_roots_summary (the ASM lane owns that, to avoid double-counting);
        // it still emits per-candidate external_root_denied on a denied jar.
        io.effective.retrieval.javaparse.enrich.ExternalRootGuard guard =
                io.effective.retrieval.javaparse.enrich.ExternalRootGuard.create(projectRoot,
                        parseSettings == null ? List.of() : parseSettings.externalDependencyRoots(),
                        generationId, context::emit);
        List<Path> admittedJars = dependencyJars.stream().filter(guard::admit).toList();
        // CG4 (Feature 276, FR-001/FR-002): obtain the run's resolved language level from the SAME shared,
        // per-run resolution the primary lane consumes (ParseService.forRun(context).resolvedLevel(),
        // run-state cached via computeIfAbsent), so the SS lane's parse level always EQUALS the primary
        // lane's. No second resolution, no hardcoded JAVA_17. The resolver owns the level-decision
        // diagnostics (FR-007) — this call only reads the cached level, it does not re-emit them.
        ParserConfiguration.LanguageLevel level =
                io.effective.retrieval.javaparse.ParseService.forRun(context).resolvedLevel();
        ParserConfiguration config =
                JavaSymbolSolverCallResolver.parserConfiguration(sourceRoots, admittedJars, level);
        return new SymbolSolverLane(new JavaSymbolSolverCallResolver(index), new JavaParser(config));
    }

    /** Best-effort discovery of dependency jars under the project root (optional enrichment). */
    private List<Path> discoverDependencyJars(Path projectRoot) {
        Path libs = projectRoot.resolve("target").resolve("dependency");
        if (!Files.isDirectory(libs)) {
            return List.of();
        }
        try (var stream = Files.walk(libs)) {
            return stream.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".jar"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private void extractFileWithSymbolSolver(
            Path projectRoot,
            Path file,
            LinkContext context,
            SymbolSolverLane lane,
            List<Link> links,
            String generationId
    ) {
        try {
            ParseResult<CompilationUnit> result = lane.parser().parse(file);
            if (!result.isSuccessful() || result.getResult().isEmpty()) {
                context.emit(diagnostic(JavaExtractionDiagnosticCodes.PARSE_FAILURE, DiagnosticSeverity.WARN,
                        "Unable to parse Java source file: " + JavaSourceRootResolver.relativize(projectRoot, file),
                        projectRoot, file, "Fix Java syntax errors or exclude this source file.", generationId,
                        Map.of("problems", result.getProblems().stream().map(Object::toString).toList())));
                return;
            }
            CompilationUnit unit = result.getResult().orElseThrow();
            String packageName = unit.getPackageDeclaration().map(declaration -> declaration.getName().asString()).orElse("");
            JavaCallResolver.FileContext fileContext = JavaCallResolver.fileContext(packageName, unit.getImports());
            String sourcePath = JavaCallEvidenceFactory.sourcePath(projectRoot, file);
            for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
                resolveMethodCallWithSolver(call, fileContext, sourcePath, lane, links, generationId, context);
            }
            for (ObjectCreationExpr call : unit.findAll(ObjectCreationExpr.class)) {
                resolveConstructorCallWithSolver(call, sourcePath, lane, links, generationId, context);
            }
        } catch (IOException ex) {
            context.emit(diagnostic(JavaExtractionDiagnosticCodes.READ_FAILURE, DiagnosticSeverity.WARN,
                    "Unable to read Java source file: " + JavaSourceRootResolver.relativize(projectRoot, file),
                    projectRoot, file, "Check file permissions and retry.", generationId,
                    Map.of("exception", ex.getClass().getName(), "message", ex.getMessage() == null ? "" : ex.getMessage())));
        } catch (RuntimeException ex) {
            context.emit(diagnostic(JavaExtractionDiagnosticCodes.TRAVERSAL_FAILURE, DiagnosticSeverity.WARN,
                    "Unable to extract Java calls from " + JavaSourceRootResolver.relativize(projectRoot, file),
                    projectRoot, file, "Inspect the source file and report unsupported Java syntax if reproducible.",
                    generationId, Map.of("exception", ex.getClass().getName(),
                    "message", ex.getMessage() == null ? "" : ex.getMessage())));
        }
    }

    private void resolveMethodCallWithSolver(
            MethodCallExpr call,
            JavaCallResolver.FileContext fileContext,
            String sourcePath,
            SymbolSolverLane lane,
            List<Link> links,
            String generationId,
            LinkContext context
    ) {
        Optional<TypeDeclaration> rawEnclosingType = call.findAncestor(TypeDeclaration.class);
        Optional<TypeDeclaration<?>> enclosingType = rawEnclosingType.map(type -> (TypeDeclaration<?>) type);
        if (enclosingType.isEmpty()) {
            return;
        }
        String enclosingTypeName = qualifiedTypeName(enclosingType.get(), fileContext.packageName());
        String sourceId = sourceArtifactId(call, enclosingType.get(), enclosingTypeName);
        JavaSymbolSolverCallResolver.Outcome outcome = lane.resolver().resolveMethod(call, sourceId);
        handleSolverOutcome(outcome, call, fileContext, sourcePath, links, context, generationId,
                snippet(call.getName(), call.getArguments().size()), call.getNameAsString(),
                call.getScope().map(Object::toString).orElse(""));
    }

    private void resolveConstructorCallWithSolver(
            ObjectCreationExpr call,
            String sourcePath,
            SymbolSolverLane lane,
            List<Link> links,
            String generationId,
            LinkContext context
    ) {
        Optional<TypeDeclaration> rawEnclosingType = call.findAncestor(TypeDeclaration.class);
        Optional<TypeDeclaration<?>> enclosingType = rawEnclosingType.map(type -> (TypeDeclaration<?>) type);
        if (enclosingType.isEmpty()) {
            return;
        }
        String packageName = call.findCompilationUnit()
                .flatMap(CompilationUnit::getPackageDeclaration)
                .map(declaration -> declaration.getName().asString()).orElse("");
        String enclosingTypeName = qualifiedTypeName(enclosingType.get(), packageName);
        String sourceId = sourceArtifactId(call, enclosingType.get(), enclosingTypeName);
        JavaSymbolSolverCallResolver.Outcome outcome = lane.resolver().resolveConstructor(call, sourceId);
        handleSolverOutcome(outcome, call, null, sourcePath, links, context, generationId,
                "new " + call.getType().getNameWithScope() + "(...)", call.getType().getNameWithScope(),
                call.getType().getNameWithScope());
    }

    private void handleSolverOutcome(
            JavaSymbolSolverCallResolver.Outcome outcome,
            Node call,
            JavaCallResolver.FileContext fileContext,
            String sourcePath,
            List<Link> links,
            LinkContext context,
            String generationId,
            String callLabel,
            String callName,
            String receiverText
    ) {
        JavaCallEvidenceFactory.CallSite callSite = new JavaCallEvidenceFactory.CallSite(call, sourcePath,
                call.toString().replaceAll("\\s+", " "));
        evidenceFactory.reducedPrecisionDiagnostic(callSite, generationId).ifPresent(context::emit);
        switch (outcome.kind()) {
            case RESOLVED -> links.add(evidenceFactory.link(outcome.resolution(), callSite, generationId));
            case AMBIGUOUS -> emitSolverDiagnostic(JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE,
                    DiagnosticSeverity.WARN, "Multiple project-local types share the simple name of the "
                            + "symbol-solver-resolved receiver: " + outcome.ambiguousType() + "." + callName,
                    "ambiguous", List.of(outcome.ambiguousType()), call, sourcePath, callLabel, generationId, context);
            case EXTERNAL -> emitSolverDiagnostic(JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET,
                    DiagnosticSeverity.INFO, "Java call targets an external dependency: " + receiverText + "." + callName,
                    "external", List.of(), call, sourcePath, callLabel, generationId, context);
            case UNRESOLVED_RECEIVER -> emitSolverDiagnostic(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED,
                    DiagnosticSeverity.WARN, "Java call receiver type could not be resolved by the symbol solver: "
                            + receiverText + "." + callName,
                    "project-local", List.of(), call, sourcePath, callLabel, generationId, context);
            default -> { }
        }
    }

    private void emitSolverDiagnostic(String code, DiagnosticSeverity severity, String message,
            String classification, List<String> candidates, Node call, String sourcePath, String callLabel,
            String generationId, LinkContext context) {
        Integer lineStart = lineStart(call).orElse(null);
        Integer lineEnd = lineEnd(call).orElse(null);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("call", callLabel);
        details.put("classification", classification);
        details.put("candidates", candidates);
        // Feature 338: EXACT_RANGE only when the node actually yielded both endpoints. `lineStart`
        // and `lineEnd` are `Optional.orElse(null)` above, so a node without a parser range reaches
        // here with both null — declaring EXACT_RANGE unconditionally would assert an exact span
        // over a location with no coordinates at all, which is the false claim this feature exists
        // to remove. Two branches with two literal members, never a nullity-keyed ternary.
        Evidence evidence;
        if (lineStart != null && lineEnd != null) {
            evidence = new Evidence(PRODUCER, sourcePath, lineStart, lineEnd, callLabel, message,
                    Confidence.HEURISTIC, EvidencePrecision.EXACT_RANGE);
        } else {
            evidence = new Evidence(PRODUCER, sourcePath, lineStart, lineEnd, callLabel, message,
                    Confidence.HEURISTIC, EvidencePrecision.FILE_LEVEL);
        }
        String action = switch (code) {
            case JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET ->
                    "No project-local edge: the call targets an external dependency.";
            case JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE ->
                    "Disambiguate the project types that share this simple name.";
            default -> "Add the receiver's type to the project index or improve type inference.";
        };
        context.emitBudgeted(new Diagnostic(code, severity, message, List.of(), sourcePath, List.of(evidence),
                action, generationId, PRODUCER, Map.copyOf(details)));
    }

    private record SymbolSolverLane(JavaSymbolSolverCallResolver resolver, JavaParser parser) {
        /**
         * CG4 (Feature 276) test seam: the {@link ParserConfiguration} the built lane's {@link JavaParser}
         * actually uses, so AC2 can assert the BUILT lane's parse language level (proving the wiring drives
         * the parse level) rather than re-calling the resolver against itself.
         */
        ParserConfiguration parserConfigurationForTest() {
            return parser.getParserConfiguration();
        }
    }

    /**
     * CG4 (Feature 276) test seam — package-private. Build the symbol-solver lane for {@code context}
     * exactly as {@link #extract(LinkContext)} does (same resolved-level wiring), and return the
     * {@link ParserConfiguration} the built lane parses with. Used only by the AC2 lane-introspection test
     * to assert the built lane's language level equals the run's resolved level. Not a public API.
     */
    ParserConfiguration symbolSolverLaneParserConfigurationForTest(LinkContext context) {
        ProjectProfile profile = context.projectProfile();
        Path projectRoot = profile.projectRoot();
        String generationId = profile.profileHash() == null || profile.profileHash().isBlank()
                ? DEFAULT_GENERATION : profile.profileHash();
        JavaSourceRootResolver.JavaSourceRootResolution roots = rootResolver.resolve(projectRoot, profile);
        JavaCallProjectIndex index = JavaCallProjectIndex.from(context.artifacts());
        io.effective.retrieval.javaparse.JavaParseSettings parseSettings =
                io.effective.retrieval.javaparse.JavaParseSettings.from(profile, d -> { });
        JavaSourceSettings settings = JavaSourceSettings.from(profile, context::emit);
        SymbolSolverLane lane =
                buildSymbolSolverLane(index, roots, settings, projectRoot, parseSettings, generationId, context);
        return lane.parserConfigurationForTest();
    }

    private void resolveMethodCall(
            MethodCallExpr call,
            JavaCallResolver.FileContext fileContext,
            String sourcePath,
            JavaCallResolver resolver,
            List<Link> links,
            String generationId,
            LinkContext context,
            java.util.function.Consumer<String> keySink,
            CallSiteRetargeter retargeter,
            BroadLedger ledger
    ) {
        Optional<TypeDeclaration> rawEnclosingType = call.findAncestor(TypeDeclaration.class);
        Optional<TypeDeclaration<?>> enclosingType = rawEnclosingType.map(type -> (TypeDeclaration<?>) type);
        if (enclosingType.isEmpty()) {
            return;
        }
        String enclosingTypeName = qualifiedTypeName(enclosingType.get(), fileContext.packageName());
        // Feature 468 (FR-002): every name in this call resolves from inside the enclosing type's body.
        JavaCallResolver.FileContext scoped = fileContext.withEnclosingType(enclosingTypeName);
        String sourceId = sourceArtifactId(call, enclosingType.get(), enclosingTypeName);
        CallSiteRetargeter.CallerIdentity caller = callerIdentity(call, enclosingType.get(), enclosingTypeName);
        JavaVisibleVariables variables = visibleVariableTypes(call, enclosingType.get(), enclosingTypeName,
                resolver, scoped, keySink);
        Optional<String> scopeType = call.getScope().flatMap(scope ->
                scope instanceof ObjectCreationExpr creation
                        ? FreshReceiver.owner(creation, call, resolver, scoped, keySink)
                        : GenericReceiver.resolve(call, scope, variables, resolver, scoped, keySink,
                                () -> scopeType(scope, variables, resolver, scoped, enclosingTypeName, keySink)));
        if (call.getScope().isPresent() && scopeType.isEmpty()) {
            // Feature 084: do NOT silently drop. Emit a budgeted honesty diagnostic so an agent can
            // tell "no dependency" (external) from "receiver untypable" (project-local gap).
            emitReceiverUnresolvedDiagnostic(call, scoped, sourcePath, resolver, context, generationId, keySink);
            // Feature 243 (FR-001/US1): if fresh bytecode resolves this dropped call to a single project
            // method, MINT the calls edge here (the heuristic emitted nothing); else keep the recall signal.
            // The link is built through the SAME evidence factory as every other calls edge so dedup/merge
            // and field-shaping are identical (no special-casing at the graph layer).
            if (retargeter != null) {
                JavaCallEvidenceFactory.CallSite cs = new JavaCallEvidenceFactory.CallSite(call, sourcePath,
                        call.toString().replaceAll("\\s+", " "));
                retargeter.recallCheckOrMint(caller, sourceId, call.getNameAsString(),
                                call.getArguments().size(), cs, generationId, context)
                        .ifPresent(res -> {
                            links.add(evidenceFactory.link(res, cs, generationId));
                            // Feature 244 (C1/C2): this MethodCallExpr is now consumed (the 243 mint owns it),
                            // so the broad pass will not re-anchor a different target to it.
                            ledger.recordEmit(res.sourceId(), res.targetId(), call);
                        });
            }
            return;
        }
        // Feature 210: the outer call's receiver type was DERIVED from a method-chain iff the scope is a
        // MethodCallExpr and we successfully typed it. Drives the HEURISTIC method-chain-receiver label
        // (the single-impl redirect inside resolveMethod still wins and keeps INFERRED).
        boolean chainedReceiver = call.getScope().map(scope -> scope instanceof MethodCallExpr).orElse(false)
                && scopeType.isPresent();
        JavaCallResolver.MethodRequest request = new JavaCallResolver.MethodRequest(sourceId, enclosingTypeName,
                scopeType, call.getScope().map(Object::toString).orElse(enclosingTypeName), call.getNameAsString(),
                call.getArguments().size(), scoped, sourcePath, snippet(call.getName(), call.getArguments().size()),
                generationId, lineStart(call), lineEnd(call), chainedReceiver);
        handleResolution(resolver.resolveMethod(request, keySink, call), call, sourcePath, links, context, generationId,
                retargeter, caller, call.getNameAsString(), call.getArguments().size(), ledger);
    }

    private void emitReceiverUnresolvedDiagnostic(
            MethodCallExpr call,
            JavaCallResolver.FileContext fileContext,
            String sourcePath,
            JavaCallResolver resolver,
            LinkContext context,
            String generationId,
            java.util.function.Consumer<String> keySink
    ) {
        Expression scope = call.getScope().orElseThrow();
        String receiver = scope.toString().replaceAll("\\s+", " ");
        // Feature 277 (CG5, E4a): for a cast receiver (possibly parenthesized), classify on the cast TARGET
        // type — not the parenthesized receiver text — so an external cast → external_dependency_target and
        // a project-local cast with an unresolved target → call_receiver_unresolved. The peel + the mint
        // path (scopeType CastExpr branch) read the same inner CastExpr so they cannot diverge.
        String classificationText = peelToCast(scope)
                .map(cast -> JavaCallProjectIndex.eraseGenericArguments(cast.getType().asString()))
                .filter(name -> !name.isBlank())
                .orElse(receiver);
        JavaCallResolver.ReceiverClassification classification =
                resolver.classifyReceiver(classificationText, fileContext, keySink);
        boolean external = classification == JavaCallResolver.ReceiverClassification.EXTERNAL;
        String code = external
                ? JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET
                : JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED;
        DiagnosticSeverity severity = external ? DiagnosticSeverity.INFO : DiagnosticSeverity.WARN;
        String classificationLabel = external ? "external" : "project-local";
        String callLabel = snippet(call.getName(), call.getArguments().size());
        String message = external
                ? "Java method call targets an external dependency: " + receiver + "." + call.getNameAsString()
                : "Java method call receiver type could not be resolved: " + receiver + "." + call.getNameAsString();
        String action = external
                ? "No project-local edge: the call targets an external dependency."
                : "Add the receiver's type to the project index or improve type inference (feature 089).";
        Integer lineStart = lineStart(call).orElse(null);
        Integer lineEnd = lineEnd(call).orElse(null);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("call", callLabel);
        details.put("receiver", receiver);
        details.put("classification", classificationLabel);
        details.put("candidates", List.of());
        // Feature 338: EXACT_RANGE only when the node actually yielded both endpoints. `lineStart`
        // and `lineEnd` are `Optional.orElse(null)` above, so a node without a parser range reaches
        // here with both null — declaring EXACT_RANGE unconditionally would assert an exact span
        // over a location with no coordinates at all, which is the false claim this feature exists
        // to remove. Two branches with two literal members, never a nullity-keyed ternary.
        Evidence evidence;
        if (lineStart != null && lineEnd != null) {
            evidence = new Evidence(PRODUCER, sourcePath, lineStart, lineEnd, callLabel, message,
                    Confidence.HEURISTIC, EvidencePrecision.EXACT_RANGE);
        } else {
            evidence = new Evidence(PRODUCER, sourcePath, lineStart, lineEnd, callLabel, message,
                    Confidence.HEURISTIC, EvidencePrecision.FILE_LEVEL);
        }
        context.emitBudgeted(new Diagnostic(code, severity, message, List.of(), sourcePath, List.of(evidence),
                action, generationId, PRODUCER, Map.copyOf(details)));
    }

    private void resolveConstructorCall(
            ObjectCreationExpr call,
            JavaCallResolver.FileContext fileContext,
            String sourcePath,
            JavaCallResolver resolver,
            List<Link> links,
            String generationId,
            LinkContext context,
            java.util.function.Consumer<String> keySink,
            CallSiteRetargeter retargeter,
            BroadLedger ledger
    ) {
        Optional<TypeDeclaration> rawEnclosingType = call.findAncestor(TypeDeclaration.class);
        Optional<TypeDeclaration<?>> enclosingType = rawEnclosingType.map(type -> (TypeDeclaration<?>) type);
        if (enclosingType.isEmpty()) {
            return;
        }
        String enclosingTypeName = qualifiedTypeName(enclosingType.get(), fileContext.packageName());
        String sourceId = sourceArtifactId(call, enclosingType.get(), enclosingTypeName);
        // Feature 468 (FR-002): the created type's name resolves from inside the enclosing type's body.
        JavaCallResolver.ConstructorRequest request = new JavaCallResolver.ConstructorRequest(sourceId,
                call.getType().getNameWithScope(), call.getArguments().size(),
                fileContext.withEnclosingType(enclosingTypeName), sourcePath,
                "new " + call.getType().getNameWithScope() + "(...)", generationId, lineStart(call), lineEnd(call));
        // Feature 278 / CG6 (FR-001): wire the retargeter into the constructor-resolution path. The funnel
        // routes the "<init>" callee through retargetConstructor (a direct constructorsByType lookup, NO
        // super-walk) so a bytecode-confirmed `new Foo(..)` edge is retargeted to the declared constructor.
        CallSiteRetargeter.CallerIdentity caller =
                callerIdentity(call, enclosingType.get(), enclosingTypeName);
        handleResolution(resolver.resolveConstructor(request, keySink), call, sourcePath, links, context,
                generationId, retargeter, caller, "<init>", call.getArguments().size(), ledger);
    }

    private void handleResolution(
            JavaCallResolver.Resolution resolution,
            Node call,
            String sourcePath,
            List<Link> links,
            LinkContext context,
            String generationId,
            CallSiteRetargeter retargeter,
            CallSiteRetargeter.CallerIdentity caller,
            String calleeName,
            int calleeArity,
            BroadLedger ledger
    ) {
        JavaCallEvidenceFactory.CallSite callSite = new JavaCallEvidenceFactory.CallSite(call, sourcePath,
                call.toString().replaceAll("\\s+", " "));
        // Feature 242 (D3) / 278 (CG6): the single funnel — apply the ranked ASM retarget/upgrade before
        // emitting. "<init>" callees route through retargetConstructor (direct constructor-index lookup, NO
        // super-walk); method callees route through retarget (the declaring-type walk).
        JavaCallResolver.Resolution effective;
        if (retargeter == null) {
            effective = resolution;
        } else if ("<init>".equals(calleeName)) {
            effective = retargeter.retargetConstructor(resolution, caller, calleeArity, callSite, generationId,
                    context);
        } else {
            effective = retargeter.retarget(resolution, caller, calleeName, calleeArity, callSite, generationId,
                    context);
        }
        effective.diagnostics().forEach(context::emitBudgeted);
        evidenceFactory.reducedPrecisionDiagnostic(callSite, generationId).ifPresent(context::emit);
        if (effective.emitsLink()) {
            links.add(evidenceFactory.link(effective, callSite, generationId));
            // Feature 244 (C1/C2): record this node + (source,target) so the broad pass neither double-anchors a
            // different target onto a node the heuristic/242 already edged, nor re-mints an already-edged pair.
            ledger.recordEmit(effective.sourceId(), effective.targetId(), call);
        }
    }

    /**
     * Feature 242 (FR-019, D5b): the structured caller identity for retargeting. Marks the caller SYNTHETIC
     * when its bytecode method would not correspond 1:1 to a named source method — i.e. the call sits inside
     * a lambda body, an anonymous/local class, or a field/static initializer — so the retargeter skips it
     * (no mis-bucketing against the outer method's invokes; lambda targets are Phase 3).
     */
    private CallSiteRetargeter.CallerIdentity callerIdentity(Node call, TypeDeclaration<?> enclosingType,
            String enclosingTypeName) {
        Optional<CallableDeclaration> callable = call.findAncestor(CallableDeclaration.class);
        if (callable.isEmpty()) {
            // Field/static initializer → bytecode caller is <init>/<clinit>: synthetic for our purposes.
            return new CallSiteRetargeter.CallerIdentity(enclosingTypeName, "<init>", 0, true);
        }
        CallableDeclaration<?> decl = callable.get();
        boolean memberOfEnclosing = decl.getParentNode().map(parent -> parent == enclosingType).orElse(false);
        boolean synthetic = !memberOfEnclosing || lambdaBetween(call, decl);
        String name = decl instanceof ConstructorDeclaration ? "<init>" : decl.getNameAsString();
        return new CallSiteRetargeter.CallerIdentity(enclosingTypeName, name, decl.getParameters().size(),
                synthetic);
    }

    private static boolean lambdaBetween(Node call, Node callable) {
        Optional<Node> parent = call.getParentNode();
        while (parent.isPresent() && parent.get() != callable) {
            if (parent.get() instanceof LambdaExpr) {
                return true;
            }
            parent = parent.get().getParentNode();
        }
        return false;
    }

    private Optional<String> scopeType(
            Expression scope,
            JavaVisibleVariables variables,
            JavaCallResolver resolver,
            JavaCallResolver.FileContext fileContext,
            String enclosingTypeName,
            java.util.function.Consumer<String> keySink
    ) {
        return scopeType(scope, variables, resolver, fileContext, enclosingTypeName, keySink, 0);
    }

    /**
     * Feature 210: depth-bounded receiver typing. {@code depth} counts the method-chain hops already
     * traversed so the {@link #MAX_CHAIN_DEPTH} bound holds across the WHOLE chain (I4). The
     * {@code NameExpr}/static-type branch is unchanged from the pre-210 behavior; the new
     * {@code MethodCallExpr} branch routes through {@link #chainedReceiverType} which recurses back into
     * THIS method for the inner call's own receiver, reusing the identical resolution path (I4).
     */
    private Optional<String> scopeType(
            Expression scope,
            JavaVisibleVariables variables,
            JavaCallResolver resolver,
            JavaCallResolver.FileContext fileContext,
            String enclosingTypeName,
            java.util.function.Consumer<String> keySink,
            int depth
    ) {
        if (scope instanceof NameExpr name) {
            String value = name.getNameAsString();
            // Feature 469 (FR-001): the map's only read; an inherited or absent name records the field keys
            // its answer depends on.
            Optional<String> declaredType = variables.lookup(value, keySink);
            if (declaredType.isPresent()) {
                List<String> candidates = resolver.resolveType(declaredType.get(), fileContext, keySink);
                return candidates.size() == 1 ? Optional.of(candidates.getFirst()) : declaredType;
            }
            List<String> typeCandidates = resolver.resolveType(value, fileContext, keySink);
            // An untyped variable (including a self-initializer) still shadows a same-named type.
            if (typeCandidates.size() == 1 && !variables.isVariable(value, keySink)) {
                return Optional.of(typeCandidates.getFirst());
            }
        } else if (scope instanceof MethodCallExpr inner) {
            return chainedReceiverType(inner, fileContext, variables, resolver, enclosingTypeName, keySink, depth);
        } else if (scope instanceof CastExpr cast) {
            // Feature 277 (CG5, D5): a cast receiver types via the cast TARGET type. A unique project-local
            // class type → that FQN; type-variable / array / generic-unresolvable / external → empty (D8).
            return castTargetType(cast, resolver, fileContext, keySink);
        } else if (scope instanceof EnclosedExpr paren) {
            // Feature 277 (CG5, D5): parentheses are not a chain hop — recurse at the SAME depth.
            return scopeType(paren.getInner(), variables, resolver, fileContext, enclosingTypeName, keySink, depth);
        } else if (scope instanceof FieldAccessExpr fieldAccess) {
            // Feature 277 (CG5, D6): type the accessed field against the resolved scope type's own+inherited
            // fields. this.x / Outer.this.x / expr.x all resolve the scope type, then look up the field.
            Optional<String> field = fieldAccessType(fieldAccess, variables, resolver, fileContext,
                    enclosingTypeName, keySink, depth);
            return field.isPresent() ? field : memberTypeScope(fieldAccess, variables, resolver, fileContext,
                    keySink);
        }
        return Optional.empty();
    }

    /**
     * Feature 476: {@code Outer.Inner.make()} parses with {@code Outer.Inner} as a field access. Java
     * reclassifies it (JLS §6.5.2): when the leading name is no variable in scope and the accessed name is
     * no field, the whole dotted text is a type name. So this runs only after the field lookup missed, and
     * only for a pure dotted name whose leading segment is not a visible variable; the text then resolves
     * as a type, partially or fully qualified, to a unique project type. Empty otherwise, and empty when a
     * type prefix has a visible field named by the next segment. A package-qualified top-level type
     * ({@code com.acme.Util.go()}) resolves here too.
     */
    private Optional<String> memberTypeScope(FieldAccessExpr fieldAccess, JavaVisibleVariables variables,
            JavaCallResolver resolver, JavaCallResolver.FileContext fileContext,
            java.util.function.Consumer<String> keySink) {
        java.util.ArrayDeque<String> segments = new java.util.ArrayDeque<>();
        Expression leading = fieldAccess;
        while (leading instanceof FieldAccessExpr access) {
            segments.addFirst(access.getNameAsString());
            leading = access.getScope();
        }
        if (!(leading instanceof NameExpr name) || variables.isVariable(name.getNameAsString(), keySink)) {
            return Optional.empty();
        }
        segments.addFirst(name.getNameAsString());
        List<String> parts = List.copyOf(segments);
        for (int i = 1; i < parts.size(); i++) {
            // JLS §6.5.2: a type prefix with a field named by the next segment makes the rest a field
            // access, whatever the field's type, so no member type is named. The probes are recorded, so
            // adding or removing that field re-links the caller.
            List<String> prefix = resolver.resolveType(String.join(".", parts.subList(0, i)), fileContext, keySink);
            if (prefix.size() == 1 && resolver.index().type(prefix.getFirst()).isPresent()
                    && visibleField(resolver.index(), prefix.getFirst(), parts.get(i), fileContext.packageName(),
                            keySink).isPresent()) {
                return Optional.empty();
            }
        }
        List<String> candidates = resolver.resolveType(String.join(".", parts), fileContext, keySink);
        return candidates.size() == 1 && resolver.index().type(candidates.getFirst()).isPresent()
                ? Optional.of(candidates.getFirst()) : Optional.empty();
    }

    /**
     * Feature 277 (CG5, D5): resolve a cast's target type to a UNIQUE project-local FQN (erase generics
     * first). A type-variable, array, generic-unresolvable, or external target yields empty (no fabricated
     * edge — D8). Shared by the mint path; the diagnostic-classify path reads the cast type name via
     * {@link #castReceiverType}.
     */
    private Optional<String> castTargetType(CastExpr cast, JavaCallResolver resolver,
            JavaCallResolver.FileContext fileContext, java.util.function.Consumer<String> keySink) {
        String typeName = JavaCallProjectIndex.eraseGenericArguments(cast.getType().asString());
        if (typeName.isBlank()) {
            return Optional.empty();
        }
        List<String> candidates = resolver.resolveType(typeName, fileContext, keySink);
        return candidates.size() == 1 ? Optional.of(candidates.getFirst()) : Optional.empty();
    }

    /**
     * Feature 277 (CG5, D5): peel {@link EnclosedExpr} wrappers to reach an inner {@link CastExpr}, else
     * empty. {@code ((Bar) o).m()} is {@code EnclosedExpr(CastExpr)} — both the mint and diagnostic-classify
     * sides use this single helper so they cannot diverge on the cast target type.
     */
    private static Optional<CastExpr> peelToCast(Expression scope) {
        Expression current = scope;
        while (current instanceof EnclosedExpr paren) {
            current = paren.getInner();
        }
        return current instanceof CastExpr cast ? Optional.of(cast) : Optional.empty();
    }

    /**
     * Feature 277 (CG5, D6): type a field-access receiver. Resolve the scope type — {@code this} → the
     * enclosing type FQN; {@code Outer.this} → resolve {@code Outer}; {@code expr} → recurse — then look up
     * the accessed field against that type's own+inherited fields (own first, then the supertype walk, D3
     * visibility) and resolve the field's declared type to a unique project-local FQN. Empty on any miss
     * (honest path).
     */
    private Optional<String> fieldAccessType(FieldAccessExpr fieldAccess, JavaVisibleVariables variables,
            JavaCallResolver resolver, JavaCallResolver.FileContext fileContext, String enclosingTypeName,
            java.util.function.Consumer<String> keySink, int depth) {
        Expression scope = fieldAccess.getScope();
        Optional<String> scopeTypeFqn;
        if (scope instanceof ThisExpr thisExpr) {
            // `this.x` (qualifier ABSENT) → enclosing type. `Outer.this.x` (qualifier PRESENT) → resolve
            // the qualifier to a UNIQUE project-local type; if it is absent/ambiguous (0 or ≥2 candidates),
            // take the honest path (empty) — do NOT fall back to the enclosing type (that would look the
            // field up on the WRONG type and mint a wrong-target edge — receiver-recall.md:25 honesty
            // invariant: unique project-local type only).
            if (thisExpr.getTypeName().isPresent()) {
                List<String> candidates = resolver.resolveType(
                        thisExpr.getTypeName().get().asString(), fileContext, keySink);
                scopeTypeFqn = candidates.size() == 1 ? Optional.of(candidates.getFirst()) : Optional.empty();
            } else {
                scopeTypeFqn = Optional.of(enclosingTypeName);
            }
        } else {
            scopeTypeFqn = scopeType(scope, variables, resolver, fileContext, enclosingTypeName, keySink, depth);
        }
        if (scopeTypeFqn.isEmpty()) {
            return Optional.empty();
        }
        String fromPackage = packageOf(resolver.index(), scopeTypeFqn.get());
        Optional<DeclaredField> field = inheritedFieldType(resolver.index(), scopeTypeFqn.get(),
                fieldAccess.getNameAsString(), fromPackage, keySink);
        if (field.isEmpty()) {
            return Optional.empty();
        }
        // Feature 468 (FR-003): the field's type is written in the file that declares the field; the
        // caller records it (FR-006), since a type-only edit there changes no other key.
        JavaResolutionKeys.fieldType(field.get().declaringType(), fieldAccess.getNameAsString(),
                field.get().fieldType()).ifPresent(keySink);
        if (GenericReceiver.formal(resolver.index(), field.get().declaringType(), field.get().fieldType(), keySink))
            return Optional.empty();
        List<String> resolved = resolver.resolveType(field.get().fieldType(),
                resolver.declaringScope(field.get().declaringType(), fileContext, keySink), keySink);
        return resolved.size() == 1 ? Optional.of(resolved.getFirst()) : Optional.empty();
    }

    /**
     * Feature 210 (FR-001, INV-1): type a {@code MethodCallExpr} receiver scope by resolving the INNER
     * call to a unique project-local method and using that method's erased {@code returnType} as the outer
     * call's static receiver type — but ONLY when every no-fabrication guard passes; otherwise
     * {@link Optional#empty()} (→ the existing receiver-unresolved diagnostic at the caller). The inner
     * call's OWN receiver is typed by recursing back into {@link #scopeType} (the SAME path the outer call
     * uses — I4) at {@code depth + 1}; an unqualified inner call resolves against the enclosing type, just
     * as the outer resolver falls back to the enclosing type when the scope is absent. Uniqueness of the
     * inner method is arity-filtered inside {@link JavaCallResolver#chainedReturnType} (I5).
     */
    private Optional<String> chainedReceiverType(
            MethodCallExpr inner,
            JavaCallResolver.FileContext fileContext,
            JavaVisibleVariables variables,
            JavaCallResolver resolver,
            String enclosingTypeName,
            java.util.function.Consumer<String> keySink,
            int depth
    ) {
        if (depth >= MAX_CHAIN_DEPTH) {
            return Optional.empty();
        }
        Optional<String> innerReceiverType;
        if (inner.getScope().isPresent()) {
            innerReceiverType = scopeType(inner.getScope().get(), variables, resolver, fileContext,
                    enclosingTypeName, keySink, depth + 1);
            if (innerReceiverType.isEmpty()) {
                return Optional.empty();
            }
        } else {
            // Unqualified inner call (e.g. `make().greet()` declared on the enclosing type): resolve the
            // inner call against the enclosing type, mirroring resolveMethod's enclosing-type fallback.
            innerReceiverType = Optional.of(enclosingTypeName);
        }
        return resolver.chainedReturnType(innerReceiverType.get(), inner.getNameAsString(),
                inner.getArguments().size(), fileContext, keySink);
    }

    /**
     * Feature 277 (CG5, D2): the visible-variable name→type map. Seeded in a strict put-order so later puts
     * win (shadowing — FR-003, data-model E3): (1) inherited supertype fields FARTHEST-first (nearer-super
     * overwrites farther); (2) the enclosing type's OWN fields (overwrites inherited); (3) params;
     * (4) locals (incl. {@code var}, typed from its initializer — D4). Net precedence
     * {@code local > param > own > nearer-super > farther-super}. The signature gained {@code
     * enclosingTypeFqn}, the {@link JavaCallResolver} (carrying the index + CG1 {@link TypeResolver}), the
     * {@link JavaCallResolver.FileContext}, and the key sink — all load-bearing for the new seeds.
     */
    private JavaVisibleVariables visibleVariableTypes(MethodCallExpr call, TypeDeclaration<?> enclosingType,
            String enclosingTypeFqn, JavaCallResolver resolver, JavaCallResolver.FileContext fileContext,
            java.util.function.Consumer<String> keySink) {
        JavaVisibleVariables variables = new JavaVisibleVariables(resolver.index());
        // (1) inherited supertype fields — farthest-first so nearer-super overwrites farther (T009).
        seedInheritedFields(variables, enclosingTypeFqn, resolver, fileContext, keySink);
        // (2) own fields — overwrite any inherited field of the same name.
        for (FieldDeclaration field : enclosingType.getFields()) {
            for (VariableDeclarator variable : field.getVariables()) {
                variables.putDeclared(variable.getNameAsString(), variable.getType().asString());
            }
        }
        call.findAncestor(CallableDeclaration.class).map(callable -> (CallableDeclaration<?>) callable).ifPresent(callable -> {
            // (3) params — overwrite any field of the same name.
            for (Parameter parameter : callable.getParameters()) {
                variables.putDeclared(parameter.getNameAsString(), parameter.getType().asString());
            }
            // (4) locals (incl. var → typed from initializer, D4/T015) — overwrite params/fields.
            for (VariableDeclarator variable : callable.findAll(VariableDeclarator.class)) {
                String varName = variable.getNameAsString();
                if (enclosingType.isNestedType() || variables.knownFormal(varName)
                        || GenericReceiver.parameterizedParent(enclosingType)) {
                    if (!EnclosingFields.inScope(variable, call)) continue;
                    if (variable.isAncestorOf(call)) {
                        // Already shadowing, but not yet initialized. Never infer a receiver from its type.
                        variables.removeDeclared(varName);
                        continue;
                    }
                }
                if (variable.getType().isVarType()) {
                    Optional<String> typed = initializerType(variable, variables, resolver, fileContext,
                            enclosingTypeFqn, keySink);
                    if (typed.isPresent()) {
                        variables.putDeclared(varName, typed.get());
                    } else {
                        // No unique project-local initializer type → leave untyped (honest path). The
                        // literal "var" type never resolves downstream, so removing/overwriting are
                        // equivalent; remove keeps the map honest.
                        variables.removeDeclared(varName);
                    }
                } else {
                    variables.putDeclared(varName, variable.getType().asString());
                }
            }
        });
        EnclosingFields.seed(call, enclosingType, variables, resolver, fileContext, keySink);
        return variables;
    }

    /**
     * Feature 277 (CG5, T009): seed the visible-variable map with inherited supertype fields, FARTHEST
     * supertype first so a nearer supertype's same-named field overwrites a farther one (nearest-super
     * wins). Each field is gated by D3 visibility relative to the call-site package. Bounded by a visited
     * cycle guard + the supertype-walk depth bound. This BULK seed is distinct from the single-field
     * {@link #inheritedFieldType} lookup used by the field-access typer (D6) — seeding needs EVERY visible
     * field, the lookup needs one.
     */
    static void seedInheritedFields(JavaVisibleVariables variables, String enclosingTypeFqn,
            JavaCallResolver resolver, JavaCallResolver.FileContext fileContext,
            java.util.function.Consumer<String> keySink) {
        JavaCallProjectIndex index = resolver.index();
        Optional<Artifact> enclosing = index.type(enclosingTypeFqn);
        if (enclosing.isEmpty()) {
            return;
        }
        String fromPackage = packageOf(index, enclosingTypeFqn);
        // BFS the CG1 supertype resolution nearest-first; iterate FARTHEST-first so plain puts make the
        // nearest declaration win (E3): a nearer supertype's same-named field overwrites a farther one.
        List<String> orderedSupertypes = new ArrayList<>();
        java.util.Set<String> visited = new java.util.HashSet<>();
        java.util.Deque<Artifact> queue = new java.util.ArrayDeque<>();
        queue.add(enclosing.get());
        visited.add(enclosingTypeFqn);
        int guard = 0;
        while (!queue.isEmpty() && guard++ < MAX_SUPERTYPE_WALK) {
            Artifact current = queue.poll();
            // Feature 469 (FR-004): this list is written in current's file; recorded on the first lookup.
            variables.walkedSupertypesOf(current);
            var parents = index.supertypeFqns(current);
            if (parents.size() < JavaCallProjectIndex.supertypeNames(current).size()) variables.unresolvedParent();
            for (String superFqn : parents) {
                if (visited.add(superFqn)) {
                    orderedSupertypes.add(superFqn);
                    variables.walked(superFqn);
                    index.type(superFqn).ifPresent(queue::add);
                }
            }
        }
        for (int i = orderedSupertypes.size() - 1; i >= 0; i--) {
            String superFqn = orderedSupertypes.get(i);
            boolean declaringIsInterface = isInterface(index, superFqn);
            // Feature 468 (FR-003): an inherited field's type is written in the supertype's file.
            JavaCallResolver.FileContext declaringScope = resolver.declaringScope(superFqn, fileContext, keySink);
            index.fieldsOf(superFqn).forEach((name, info) -> {
                if (!fieldVisibleFrom(info, fromPackage, declaringIsInterface)) {
                    return;
                }
                variables.inheritedName(name);
                // Resolve the inherited field's declared type to a UNIQUE project-local FQN here (D8 — no
                // fabrication on an ambiguous simple name). Seeding the resolved FQN (not the raw simple
                // name) keeps the no-second-scheme contract while ensuring an ambiguous field type leaves
                // the receiver UNTYPED → the honest receiver-unresolved path (AC1-ambiguous), not a guess.
                JavaResolutionKeys.fieldType(superFqn, name, info.fieldType()).ifPresent(keySink);
                if (GenericReceiver.formal(index, superFqn, info.fieldType(), keySink)) {
                    variables.genericField(name);
                    return;
                }
                List<String> resolved = resolver.resolveType(info.fieldType(), declaringScope, keySink);
                if (resolved.size() == 1) {
                    variables.seedInherited(name, resolved.getFirst());
                }
            });
        }
    }

    /**
     * Feature 277 (CG5, T007/D6): the single-field inherited-type lookup shared by the field-access scope
     * typer. Checks {@code baseTypeFqn}'s OWN fields FIRST (so a scope type's own field resolves), then
     * walks supertypes nearest-first; returns the NEAREST visible field's declared-type STRING with the
     * type that declares it (resolved to an FQN downstream via {@code resolveType} in that type's scope,
     * feature 468), else empty. D3 visibility gating relative to {@code
     * fromPackage}. Distinct from {@link #seedInheritedFields} (which seeds every visible field) — this
     * returns exactly one.
     */
    /** Feature 468 (FR-003): a field's declared type with the type whose body declares it. */
    private record DeclaredField(String declaringType, String fieldType) {
    }

    private Optional<DeclaredField> inheritedFieldType(JavaCallProjectIndex index, String baseTypeFqn,
            String fieldName, String fromPackage, java.util.function.Consumer<String> keySink) {
        return visibleField(index, baseTypeFqn, fieldName, fromPackage, keySink)
                .flatMap(hit -> Optional.ofNullable(hit.info().fieldType()).filter(s -> !s.isBlank())
                        .map(type -> new DeclaredField(hit.declaringType(), type)));
    }

    /** Feature 476: the first visible field of that name, own or inherited, typed or not. */
    private record VisibleField(String declaringType, JavaCallProjectIndex.FieldInfo info) {
    }

    private Optional<VisibleField> visibleField(JavaCallProjectIndex index, String baseTypeFqn,
            String fieldName, String fromPackage, java.util.function.Consumer<String> keySink) {
        java.util.Set<String> visited = new java.util.HashSet<>();
        java.util.Deque<String> queue = new java.util.ArrayDeque<>();
        queue.add(baseTypeFqn);
        boolean ownType = true;
        int guard = 0;
        while (!queue.isEmpty() && guard++ < MAX_SUPERTYPE_WALK) {
            String fqn = queue.poll();
            if (!visited.add(fqn)) {
                continue;
            }
            // Feature 469 (FR-001…FR-003): presence on every type consulted, hit or miss; visibility and kind
            // where declared. The walk stops at the first visible hit, and so do the keys.
            JavaVisibleVariables.recordFieldProbe(index, fqn, fieldName, keySink);
            JavaCallProjectIndex.FieldInfo info = index.fieldsOf(fqn).get(fieldName);
            if (info != null) {
                // The base type's OWN fields are always visible to itself; supertype fields are D3-gated.
                if (ownType || fieldVisibleFrom(info, fromPackage, isInterface(index, fqn))) {
                    return Optional.of(new VisibleField(fqn, info));
                }
            }
            ownType = false;
            index.type(fqn).ifPresent(artifact -> {
                // Feature 469 (FR-004): the supertype list is written in fqn's file.
                keySink.accept(JavaResolutionKeys.supertypes(artifact));
                JavaResolutionKeys.supertypeNameProbes(artifact).forEach(keySink);
                index.supertypeFqns(artifact).forEach(queue::add);
            });
        }
        return Optional.empty();
    }

    /**
     * Feature 277 (CG5, T008/D3): inherited-field visibility evaluated relative to the call-site package.
     * {@code private} is never inherited; {@code package-private} only same-package; {@code protected}/
     * {@code public} always. Interface fields are implicitly {@code public static final} — JavaParser
     * records them as {@code package-private} (no explicit modifier), so a field whose DECLARING type is an
     * interface is always visible (AC1-interface).
     */
    static boolean fieldVisibleFrom(JavaCallProjectIndex.FieldInfo info, String fromPackage,
            boolean declaringIsInterface) {
        String visibility = info.visibility();
        if ("public".equals(visibility) || "protected".equals(visibility)) {
            return true;
        }
        if (declaringIsInterface) {
            return true; // interface constants are implicitly public
        }
        if ("private".equals(visibility)) {
            return false;
        }
        // package-private: visible only when the declaring field's package == the call-site package.
        return info.packageName() != null && info.packageName().equals(fromPackage);
    }

    private static boolean isInterface(JavaCallProjectIndex index, String typeFqn) {
        return index.type(typeFqn).map(artifact -> "java.interface".equals(artifact.kind())).orElse(false);
    }

    static final int MAX_SUPERTYPE_WALK = 30;

    /**
     * Feature 277 (CG5, T015/D4): type a {@code var} local from its initializer to a UNIQUE project-local
     * FQN, bounded by {@link #MAX_CHAIN_DEPTH}. Routes the initializer through the SAME machinery (no second
     * typer): method-call/chain → {@link #scopeType} → {@code chainedReturnType}; {@code new X()} →
     * {@code resolveType} size==1; cast/parenthesized → the D5 branches (via {@code scopeType});
     * field-access → the D6 branch (via {@code scopeType}). Literal / ternary / lambda / array / unresolved
     * → empty (no entry → the dependent call takes the honest path).
     */
    private Optional<String> initializerType(VariableDeclarator variable, JavaVisibleVariables variables,
            JavaCallResolver resolver, JavaCallResolver.FileContext fileContext, String enclosingTypeName,
            java.util.function.Consumer<String> keySink) {
        Optional<Expression> initializer = variable.getInitializer();
        if (initializer.isEmpty()) {
            return Optional.empty();
        }
        Expression init = initializer.get();
        if (init instanceof ObjectCreationExpr creation) {
            // new X() → the created type, resolved to a unique project-local FQN.
            List<String> candidates = resolver.resolveType(creation.getType().getNameWithScope(), fileContext, keySink);
            return candidates.size() == 1 ? Optional.of(candidates.getFirst()) : Optional.empty();
        }
        // Method-call / chain, cast, parenthesized, field-access all route through scopeType (which itself
        // bounds chains by MAX_CHAIN_DEPTH). A literal / ternary / lambda / array returns empty there.
        return scopeType(init, variables, resolver, fileContext, enclosingTypeName, keySink, 0);
    }

    /**
     * The package a type records for itself. Feature 519: a local type is named {@code pkg.Outer.Local},
     * so splitting the name at its last dot would yield {@code pkg.Outer} and hide every package-private
     * field it inherits; a name split is the fallback only for a type the index does not hold.
     */
    private static String packageOf(JavaCallProjectIndex index, String qualifiedName) {
        Optional<Artifact> type = qualifiedName == null ? Optional.empty() : index.type(qualifiedName);
        if (type.isPresent()) {
            return JavaTypeScope.packageField(type.get());
        }
        int dot = qualifiedName == null ? -1 : qualifiedName.lastIndexOf('.');
        return dot <= 0 ? "" : qualifiedName.substring(0, dot);
    }

    private String sourceArtifactId(Node call, TypeDeclaration<?> enclosingType, String enclosingTypeName) {
        Optional<MethodDeclaration> method = call.findAncestor(MethodDeclaration.class);
        if (method.isPresent()) {
            return ArtifactIds.javaMethod(enclosingTypeName, method.get().getNameAsString(),
                    method.get().getParameters().stream().map(JavaCallLinkExtractor::parameterTypeForSignature).toList());
        }
        Optional<ConstructorDeclaration> constructor = call.findAncestor(ConstructorDeclaration.class);
        if (constructor.isPresent()) {
            return ArtifactIds.javaConstructor(enclosingTypeName,
                    constructor.get().getParameters().stream().map(JavaCallLinkExtractor::parameterTypeForSignature).toList());
        }
        return typeArtifactId(enclosingType, enclosingTypeName);
    }

    static String typeArtifactId(TypeDeclaration<?> type, String qualifiedName) {
        if (type.isClassOrInterfaceDeclaration() && type.asClassOrInterfaceDeclaration().isInterface()) {
            return ArtifactIds.javaInterface(qualifiedName);
        }
        if (type.isEnumDeclaration()) {
            return ArtifactIds.javaEnum(qualifiedName);
        }
        if (type.isRecordDeclaration()) {
            return ArtifactIds.javaRecord(qualifiedName);
        }
        if (type.isAnnotationDeclaration()) {
            return ArtifactIds.javaAnnotation(qualifiedName);
        }
        return ArtifactIds.javaClass(qualifiedName);
    }

    /**
     * The stored qualified name of {@code type}: its package, then the name of every type declaration that
     * lexically encloses it, outermost first. Feature 519: the walk passes through method bodies, initializers,
     * anonymous class bodies and enum-constant bodies, so a local class {@code Local} declared in a method of
     * {@code pkg.Outer} is {@code pkg.Outer.Local}. Before 519 the walk stopped at the first ancestor that was not a
     * type declaration and stored it as {@code pkg.Local}: a name no source spelling reaches, and one that
     * collides with a real top-level {@code pkg.Local} in another file. The declaration factory and every link
     * extractor call this one method, so an artifact id and a link endpoint cannot disagree.
     */
    static String qualifiedTypeName(TypeDeclaration<?> type, String packageName) {
        List<String> names = new ArrayList<>();
        for (Node current = type; current != null; current = current.getParentNode().orElse(null)) {
            if (current instanceof TypeDeclaration<?> declaration) {
                names.add(0, declaration.getNameAsString());
            }
        }
        String joined = String.join(".", names);
        return packageName == null || packageName.isBlank() ? joined : packageName + "." + joined;
    }

    private List<Path> javaFiles(Path root, Path projectRoot, LinkContext context, String generationId) {
        if (!Files.exists(root)) {
            return List.of();
        }
        try (var stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !rootResolver.isGeneratedPath(root.relativize(path)))
                    // Feature 098: drop files excluded by project-wide selection before resolving links.
                    .filter(path -> context.accepts(JavaSourceRootResolver.relativize(projectRoot, path)))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        } catch (IOException ex) {
            context.emit(diagnostic(JavaExtractionDiagnosticCodes.READ_FAILURE, DiagnosticSeverity.WARN,
                    "Unable to walk Java source root: " + JavaSourceRootResolver.relativize(projectRoot, root),
                    projectRoot, root, "Check source root permissions and retry.", generationId,
                    Map.of("exception", ex.getClass().getName(), "message", ex.getMessage() == null ? "" : ex.getMessage())));
            return List.of();
        }
    }

    /**
     * Feature 244 (C1/C2): the per-file ledger the heuristic/242/243 emit sites populate so the broad pass can
     * (a) avoid re-anchoring a different target onto an already-edged node, and (b) suppress minting a (caller,target)
     * pair the earlier lanes already emitted. Consumed nodes use IDENTITY semantics — JavaParser nodes {@code .equals}
     * structurally, so a plain {@code HashSet} would collapse distinct same-text call sites and corrupt the
     * single-unconsumed-node count.
     */
    private static final class BroadLedger {
        private final java.util.Set<MethodCallExpr> consumedNodes =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        // Feature 245 (FR-015): a SEPARATE identity set for consumed method-reference nodes. Kept distinct from
        // the 244 MethodCallExpr set so the 244 consumed-node count + recordEmit path stay byte-identical; the
        // two node types are disjoint and no other lane touches MethodReferenceExpr. Identity semantics are
        // mandatory — JavaParser nodes .equals structurally, so a HashSet would collapse same-text references.
        private final java.util.Set<MethodReferenceExpr> consumedMethodRefNodes =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        // Feature 246 (FR-004): a SEPARATE identity set for consumed LAMBDA-BODY MethodCallExpr nodes. Kept
        // distinct from the 244 consumedNodes set so 244's consumed-node count + recordEmit path stay
        // byte-identical (FR-012); the lambda lane anchors to the complementary node set (lambda-body nodes
        // that 244/245 exclude via caller.synthetic()).
        private final java.util.Set<MethodCallExpr> lambdaConsumedNodes =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        private final Map<String, java.util.Set<String>> emittedTargetsByCaller = new java.util.HashMap<>();

        void recordEmit(String sourceId, String targetId, Node node) {
            emittedTargetsByCaller.computeIfAbsent(sourceId, key -> new java.util.HashSet<>()).add(targetId);
            if (node instanceof MethodCallExpr methodCall) {
                consumedNodes.add(methodCall);
            }
        }

        /** Feature 245: record a minted method-ref edge — adds the (caller,target) pair to the shared dedup set
         * AND marks the anchoring {@link MethodReferenceExpr} consumed (its own identity set). */
        void recordMethodRefEmit(String sourceId, String targetId, MethodReferenceExpr node) {
            emittedTargetsByCaller.computeIfAbsent(sourceId, key -> new java.util.HashSet<>()).add(targetId);
            consumedMethodRefNodes.add(node);
        }

        boolean isConsumed(MethodCallExpr node) {
            return consumedNodes.contains(node);
        }

        boolean isMethodRefConsumed(MethodReferenceExpr node) {
            return consumedMethodRefNodes.contains(node);
        }

        /** Feature 246: record a minted lambda-body edge — adds the (caller,target) pair to the shared dedup
         * set AND marks the anchoring lambda-body {@link MethodCallExpr} consumed (its OWN identity set, NOT
         * 244's {@code consumedNodes}, so the 244/245 lanes stay byte-identical). */
        void recordLambdaEmit(String sourceId, String targetId, MethodCallExpr node) {
            emittedTargetsByCaller.computeIfAbsent(sourceId, key -> new java.util.HashSet<>()).add(targetId);
            lambdaConsumedNodes.add(node);
        }

        boolean isLambdaConsumed(MethodCallExpr node) {
            return lambdaConsumedNodes.contains(node);
        }

        java.util.Set<String> emittedTargets(String sourceId) {
            // Return the LIVE backing set (not a detached empty default) so a broad mint recorded mid-pass is seen
            // by the rest of the per-caller loop — the alreadyEdged guard stays correct even for callers the prior
            // lanes left un-edged (plan/post-impl-critique M1).
            return emittedTargetsByCaller.computeIfAbsent(sourceId, key -> new java.util.HashSet<>());
        }
    }

    /**
     * Feature 244 (FR-003..FR-012): the broad per-caller bytecode-enumeration mint pass. For each non-synthetic caller
     * in this file, enumerate its fresh bytecode invokes ({@code callsFrom}), and for each that resolves to a project
     * method NOT already edged from this caller, MINT a {@code calls} edge — but ONLY when exactly one UNCONSUMED
     * ranged {@code MethodCallExpr} of that (name, arity) exists in the caller's own body (the single-unconsumed-node
     * gate bounds mis-anchoring to zero; plan-critique C2). Body-scoping is by {@code sourceId} (full signature) so
     * overloads sharing an arity-keyed caller key each anchor only to their own nodes (R8). The mint reuses
     * {@code Resolution.minted}/{@code bytecode-minted} + the standard evidence factory so dedup/merge are identical to
     * 243; the only differences are a broad-lane reason and the {@code CALL_MINTED_BROAD} audit diagnostic. The broad
     * lane emits NO {@code missing-from-graph} residual (FR-009/H1): the 243 metric stays pristine.
     */
    private void broadMintPass(CompilationUnit unit, JavaCallResolver.FileContext fileContext, String sourcePath,
            List<Link> links, BroadLedger ledger, CallSiteRetargeter retargeter, String generationId,
            LinkContext context) {
        // Group this file's method-call nodes by caller artifact (sourceId). The nodes themselves ARE the caller's
        // candidate anchors — body-scoped by construction (a node maps to exactly one enclosing member's sourceId).
        Map<String, CallSiteRetargeter.CallerIdentity> callerById = new LinkedHashMap<>();
        Map<String, List<MethodCallExpr>> callsByCaller = new LinkedHashMap<>();
        for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
            Optional<TypeDeclaration> rawType = call.findAncestor(TypeDeclaration.class);
            if (rawType.isEmpty()) {
                continue;
            }
            TypeDeclaration<?> enclosingType = (TypeDeclaration<?>) rawType.get();
            String enclosingTypeName = qualifiedTypeName(enclosingType, fileContext.packageName());
            String sourceId = sourceArtifactId(call, enclosingType, enclosingTypeName);
            callerById.putIfAbsent(sourceId, callerIdentity(call, enclosingType, enclosingTypeName));
            callsByCaller.computeIfAbsent(sourceId, key -> new ArrayList<>()).add(call);
        }
        for (Map.Entry<String, CallSiteRetargeter.CallerIdentity> entry : callerById.entrySet()) {
            String sourceId = entry.getKey();
            CallSiteRetargeter.CallerIdentity caller = entry.getValue();
            if (caller.synthetic()) {
                continue; // lambda/anonymous/initializer bodies — bytecode caller is not 1:1 (FR-014).
            }
            // Unconsumed ranged candidate nodes in THIS caller body, grouped by name#arity.
            Map<String, List<MethodCallExpr>> candidatesBySignature = new LinkedHashMap<>();
            for (MethodCallExpr call : callsByCaller.get(sourceId)) {
                if (call.getRange().isEmpty() || ledger.isConsumed(call)) {
                    continue;
                }
                candidatesBySignature.computeIfAbsent(
                        call.getNameAsString() + "#" + call.getArguments().size(), key -> new ArrayList<>()).add(call);
            }
            if (candidatesBySignature.isEmpty()) {
                continue; // nothing anchorable — all invokes are synthetic or already consumed.
            }
            // Feature 302: a LOCAL copy of the ledger snapshot. Today at most one mint happens per
            // signature, so cross-signature behavior is unchanged; the copy only adds the intra-signature
            // dedup the new multi-mint path needs (two decisive lines resolving to the SAME target must
            // still yield one edge).
            java.util.Set<String> alreadyEdged = new java.util.LinkedHashSet<>(ledger.emittedTargets(sourceId));
            for (io.effective.retrieval.javaparse.spi.CalleeSignature signature : retargeter.callsFrom(caller)) {
                List<MethodCallExpr> candidates = candidatesBySignature.get(signature.name() + "#" + signature.arity());
                if (candidates == null || candidates.isEmpty()) {
                    continue; // nothing anchorable: every node is synthetic or already consumed (C2).
                }
                if (candidates.size() == 1) {
                    mintBroad(candidates.get(0), caller, signature, sourceId, sourcePath, alreadyEdged, links,
                            ledger, retargeter, generationId, context);
                    continue;
                }
                // Feature 302 (FR-007): >1 unconsumed candidate shares this name#arity. Today that is an
                // unconditional skip. Select the anchor by CONTAINMENT of a compiler-attributed invoke line,
                // using the NON-EMITTING lines probe so a signature we cannot anchor stays as silent as it is
                // today (no resolution attempted ⇒ no ambiguity diagnostic). Iterate ALL decisive lines: two
                // different targets at two lines are two legitimate mints, and stopping at the first would
                // silently halve the recovery.
                java.util.Set<MethodCallExpr> usedNodes = new java.util.LinkedHashSet<>();
                for (Integer line : retargeter.callSiteLines(caller, signature.name(), signature.arity())) {
                    MethodCallExpr anchor = uniqueContaining(candidates, usedNodes, line);
                    if (anchor == null) {
                        continue; // 0 or >1 containing candidates (nested / same-line) → not decisive, never guess.
                    }
                    usedNodes.add(anchor);
                    mintBroad(anchor, caller, signature, sourceId, sourcePath, alreadyEdged, links, ledger,
                            retargeter, generationId, context);
                }
            }
        }
    }

    /**
     * Feature 302 (FR-005/FR-007): the single candidate whose source range CONTAINS {@code line}, or
     * {@code null} when zero or more than one does. Containment, never equality — a chained call's node
     * begins on one line and its invoke is attributed to another. Nodes already anchored in this pass are
     * excluded so one node cannot be anchored twice when two attributed lines fall inside its range.
     */
    private static MethodCallExpr uniqueContaining(List<MethodCallExpr> candidates,
            java.util.Set<MethodCallExpr> usedNodes, int line) {
        MethodCallExpr found = null;
        for (MethodCallExpr candidate : candidates) {
            if (usedNodes.contains(candidate)) {
                continue;
            }
            io.effective.retrieval.javaparse.spi.CallSiteQuery.Range range =
                    CallSiteRetargeter.rangeOf(candidate);
            if (range == null || !range.contains(line)) {
                continue;
            }
            if (found != null) {
                return null; // >1 containing candidate → not decisive (FR-008: abstain, never rank).
            }
            found = candidate;
        }
        return found;
    }

    /**
     * Feature 244 mint, with the feature 302 (FR-007a) range binding: resolve using the ANCHOR's own range
     * so the minted edge and its evidence describe the same call site. No-ops when the target is
     * unresolvable, external, or already edged from this caller.
     */
    private void mintBroad(MethodCallExpr node, CallSiteRetargeter.CallerIdentity caller,
            io.effective.retrieval.javaparse.spi.CalleeSignature signature, String sourceId, String sourcePath,
            java.util.Set<String> alreadyEdged, List<Link> links, BroadLedger ledger,
            CallSiteRetargeter retargeter, String generationId, LinkContext context) {
        Optional<CallSiteRetargeter.BroadTarget> target = retargeter.resolveBroadTarget(caller,
                signature.name(), signature.arity(), CallSiteRetargeter.rangeOf(node));
        if (target.isEmpty() || alreadyEdged.contains(target.get().targetId())) {
            return; // unresolvable/external/ambiguous bucket, or already edged from this caller.
        }
        JavaCallEvidenceFactory.CallSite callSite = new JavaCallEvidenceFactory.CallSite(node, sourcePath,
                node.toString().replaceAll("\\s+", " "));
        JavaCallResolver.Resolution resolution = JavaCallResolver.Resolution.minted(sourceId,
                target.get().targetId(), "method", target.get().reason(),
                "Minted from bytecode ground truth via broad enumeration; the heuristic dropped this call");
        links.add(evidenceFactory.link(resolution, callSite, generationId));
        ledger.recordEmit(sourceId, target.get().targetId(), node);
        alreadyEdged.add(target.get().targetId());
        emitBroadMintDiagnostic(context, sourcePath, generationId, caller, target.get().targetId(), node);
    }

    private void emitBroadMintDiagnostic(LinkContext context, String sourcePath, String generationId,
            CallSiteRetargeter.CallerIdentity caller, String targetId, MethodCallExpr node) {
        Integer line = node.getRange().map(range -> range.begin.line).orElse(null);
        String message = "Minted calls edge via broad bytecode enumeration: " + caller.ownerFqn() + "#"
                + caller.name() + " → " + targetId + " (heuristic dropped this call).";
        // Feature 338: `line` is the range's BEGIN line repeated; the real end line was available and
        // discarded, so the recorded pair only starts the fact, it does not bound it.
        Evidence evidence = new Evidence(PRODUCER, sourcePath, line, line,
                node.toString().replaceAll("\\s+", " "), message, Confidence.INFERRED,
                EvidencePrecision.PARTIAL_LINE);
        context.emitBudgeted(new Diagnostic(JavaExtractionDiagnosticCodes.CALL_MINTED_BROAD, DiagnosticSeverity.INFO,
                message, List.of(), sourcePath, List.of(evidence), "Bytecode-confirmed broad call resolution.",
                generationId, PRODUCER, Map.of("caller", caller.ownerFqn() + "#" + caller.name(), "target", targetId)));
    }

    /**
     * Feature 245 (FR-006..FR-013): the method-reference mint pass. For each non-synthetic caller in this file,
     * enumerate its decoded bytecode method-reference targets ({@code methodReferencesFrom}) and, for each that
     * resolves to a project method NOT already edged from this caller, MINT a {@code calls} edge anchored to the
     * matching {@code MethodReferenceExpr} node — but ONLY under the BIDIRECTIONAL gate (FR-008): exactly one
     * decoded target carries that name AND exactly one unconsumed ranged {@code MethodReferenceExpr} of that
     * identifier exists in the caller body. (Unlike 244's {@code name#arity} key, a {@code MethodReferenceExpr}
     * has no call-site arity, so the target side must also be guarded.) Resolution is DIRECT via
     * {@code resolveMethodReferenceTarget} (no bucket); the mint reuses {@code Resolution.minted}/{@code
     * bytecode-minted} + the standard evidence factory so dedup/merge match 243/244. Shares the same
     * {@link BroadLedger} (so already-edged pairs from 243/244 are suppressed) but tracks its own
     * {@code MethodReferenceExpr} identity set. Emits NO {@code missing-from-graph} (FR-011).
     */
    private void methodReferenceMintPass(CompilationUnit unit, JavaCallResolver.FileContext fileContext,
            String sourcePath, List<Link> links, BroadLedger ledger, CallSiteRetargeter retargeter,
            String generationId, LinkContext context) {
        Map<String, CallSiteRetargeter.CallerIdentity> callerById = new LinkedHashMap<>();
        Map<String, List<MethodReferenceExpr>> refsByCaller = new LinkedHashMap<>();
        for (MethodReferenceExpr ref : unit.findAll(MethodReferenceExpr.class)) {
            Optional<TypeDeclaration> rawType = ref.findAncestor(TypeDeclaration.class);
            if (rawType.isEmpty()) {
                continue;
            }
            TypeDeclaration<?> enclosingType = (TypeDeclaration<?>) rawType.get();
            String enclosingTypeName = qualifiedTypeName(enclosingType, fileContext.packageName());
            CallSiteRetargeter.CallerIdentity refCaller = callerIdentity(ref, enclosingType, enclosingTypeName);
            if (refCaller.synthetic()) {
                // FR-007/FR-008: a ref nested in a lambda/anonymous/initializer sub-body is NOT part of the
                // enclosing member's own body — its indy lives in the synthesized lambda$* method (filtered on
                // the bytecode side), so it has no target in the outer caller's enumeration. Excluding it here is
                // required so it cannot inflate the same-identifier candidate count and falsely skip a legitimate
                // top-level ref (post-impl-critique HIGH-1).
                continue;
            }
            String sourceId = sourceArtifactId(ref, enclosingType, enclosingTypeName);
            callerById.putIfAbsent(sourceId, refCaller);
            refsByCaller.computeIfAbsent(sourceId, key -> new ArrayList<>()).add(ref);
        }
        for (Map.Entry<String, CallSiteRetargeter.CallerIdentity> entry : callerById.entrySet()) {
            String sourceId = entry.getKey();
            CallSiteRetargeter.CallerIdentity caller = entry.getValue();
            if (caller.synthetic()) {
                continue; // ref inside a lambda/anonymous/initializer body — bytecode caller is not 1:1 (FR-007).
            }
            List<io.effective.retrieval.javaparse.spi.MethodReferenceFacts> facts =
                    retargeter.methodReferencesFrom(caller);
            if (facts.isEmpty()) {
                continue;
            }
            // BIDIRECTIONAL gate, target side (FR-008): count decoded targets by name; a name shared by >1 target
            // (overloaded refs) is ambiguous to the name-only anchor → skip it.
            Map<String, Integer> targetCountByName = new LinkedHashMap<>();
            for (io.effective.retrieval.javaparse.spi.MethodReferenceFacts f : facts) {
                targetCountByName.merge(f.name(), 1, Integer::sum);
            }
            // Unconsumed ranged method-reference candidate nodes in THIS caller body, grouped by identifier.
            Map<String, List<MethodReferenceExpr>> candidatesByIdentifier = new LinkedHashMap<>();
            for (MethodReferenceExpr ref : refsByCaller.get(sourceId)) {
                if (ref.getRange().isEmpty() || ledger.isMethodRefConsumed(ref)) {
                    continue;
                }
                candidatesByIdentifier.computeIfAbsent(ref.getIdentifier(), key -> new ArrayList<>()).add(ref);
            }
            if (candidatesByIdentifier.isEmpty()) {
                continue;
            }
            java.util.Set<String> alreadyEdged = ledger.emittedTargets(sourceId);
            for (io.effective.retrieval.javaparse.spi.MethodReferenceFacts f : facts) {
                if (targetCountByName.get(f.name()) != 1) {
                    continue; // target-side ambiguity (FR-008): >1 decoded target shares this name → skip.
                }
                List<MethodReferenceExpr> candidates = candidatesByIdentifier.get(f.name());
                if (candidates == null || candidates.size() != 1) {
                    continue; // node-side gate: 0 (consumed/none) or >1 (ambiguous anchor) → skip.
                }
                Optional<CallSiteRetargeter.BroadTarget> target = retargeter.resolveMethodReferenceTarget(f);
                if (target.isEmpty() || alreadyEdged.contains(target.get().targetId())) {
                    continue; // external/unmapped (silent), or already edged from this caller.
                }
                MethodReferenceExpr node = candidates.get(0);
                JavaCallEvidenceFactory.CallSite callSite = new JavaCallEvidenceFactory.CallSite(node, sourcePath,
                        node.toString().replaceAll("\\s+", " "));
                JavaCallResolver.Resolution resolution = JavaCallResolver.Resolution.minted(sourceId,
                        target.get().targetId(), "method", target.get().reason(),
                        "Minted from bytecode ground truth via method-reference (invokedynamic) decode");
                links.add(evidenceFactory.link(resolution, callSite, generationId));
                ledger.recordMethodRefEmit(sourceId, target.get().targetId(), node);
                emitMethodRefMintDiagnostic(context, sourcePath, generationId, caller, target.get().targetId(), node);
            }
        }
    }

    private void emitMethodRefMintDiagnostic(LinkContext context, String sourcePath, String generationId,
            CallSiteRetargeter.CallerIdentity caller, String targetId, MethodReferenceExpr node) {
        Integer line = node.getRange().map(range -> range.begin.line).orElse(null);
        String message = "Minted calls edge via method-reference decode: " + caller.ownerFqn() + "#"
                + caller.name() + " → " + targetId + " (invokedynamic LambdaMetafactory implMethod).";
        // Feature 338: `line` is the range's BEGIN line repeated; the real end line was available and
        // discarded, so the recorded pair only starts the fact, it does not bound it.
        Evidence evidence = new Evidence(PRODUCER, sourcePath, line, line,
                node.toString().replaceAll("\\s+", " "), message, Confidence.INFERRED,
                EvidencePrecision.PARTIAL_LINE);
        context.emitBudgeted(new Diagnostic(JavaExtractionDiagnosticCodes.CALL_MINTED_METHODREF,
                DiagnosticSeverity.INFO, message, List.of(), sourcePath, List.of(evidence),
                "Bytecode-confirmed method-reference call resolution.", generationId, PRODUCER,
                Map.of("caller", caller.ownerFqn() + "#" + caller.name(), "target", targetId)));
    }

    /**
     * Feature 246 (FR-004..FR-016): the lambda-body mint pass. Groups every {@code MethodCallExpr} located
     * INSIDE a lambda body of a REAL enclosing member ({@code lambdaBetween} true AND the enclosing callable is
     * a direct member of the enclosing type — the latter excludes anon/local-class-in-lambda bodies, which
     * compile to separate classes; C1) by the enclosing member's {@code sourceId}. For each enclosing member it
     * enumerates that member's lambda-body invokes ({@code lambdaCallsFrom}, name-keyed over-union across
     * overloads) and mints a {@code calls} edge {@code enclosing → target} ONLY when: (R4) exactly one DISTINCT
     * target carries that {@code name#arity} in the union; ({@code declaringMethod}) it resolves to a project
     * method NOT already edged from this member; and exactly one UNCONSUMED ranged lambda-body
     * {@code MethodCallExpr} of that {@code name#arity} exists in the member (single-node gate; two lambdas
     * calling the same target → &gt;1 → skip, FR-016). Reuses {@code Resolution.minted}/{@code bytecode-minted} +
     * the standard evidence factory so dedup/merge match 243/244/245. Shares the ledger (dedup vs prior lanes)
     * but a SEPARATE lambda-consumed node set (FR-012). Emits NO {@code missing-from-graph} (FR-008). A
     * {@code super::} synthetic-bridge invoke has no {@code MethodCallExpr} → silent (FR-010).
     */
    private void lambdaBodyMintPass(CompilationUnit unit, JavaCallResolver.FileContext fileContext,
            String sourcePath, List<Link> links, BroadLedger ledger, CallSiteRetargeter retargeter,
            String generationId, LinkContext context) {
        Map<String, CallSiteRetargeter.CallerIdentity> enclosingById = new LinkedHashMap<>();
        Map<String, List<MethodCallExpr>> lambdaCallsByEnclosing = new LinkedHashMap<>();
        for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
            Optional<TypeDeclaration> rawType = call.findAncestor(TypeDeclaration.class);
            Optional<CallableDeclaration> callable = call.findAncestor(CallableDeclaration.class);
            if (rawType.isEmpty() || callable.isEmpty()) {
                continue; // no enclosing type, or a field/static initializer (no real enclosing method, FR-017).
            }
            TypeDeclaration<?> enclosingType = (TypeDeclaration<?>) rawType.get();
            CallableDeclaration<?> decl = callable.get();
            boolean memberOfEnclosing = decl.getParentNode().map(parent -> parent == enclosingType).orElse(false);
            if (!memberOfEnclosing || !lambdaBetween(call, decl)) {
                continue; // not a lambda-body call of a direct member (broad/methodref lanes or out of scope).
            }
            String enclosingTypeName = qualifiedTypeName(enclosingType, fileContext.packageName());
            String sourceId = sourceArtifactId(call, enclosingType, enclosingTypeName);
            String name = decl instanceof ConstructorDeclaration ? "<init>" : decl.getNameAsString();
            // The ENCLOSING REAL caller identity (non-synthetic) for the name-keyed lambda enumeration query.
            enclosingById.putIfAbsent(sourceId, new CallSiteRetargeter.CallerIdentity(
                    enclosingTypeName, name, decl.getParameters().size(), false));
            lambdaCallsByEnclosing.computeIfAbsent(sourceId, key -> new ArrayList<>()).add(call);
        }
        for (Map.Entry<String, CallSiteRetargeter.CallerIdentity> entry : enclosingById.entrySet()) {
            String sourceId = entry.getKey();
            List<io.effective.retrieval.javaparse.spi.LambdaCallFacts> facts =
                    retargeter.lambdaCallsFrom(entry.getValue());
            if (facts.isEmpty()) {
                continue;
            }
            // Target-side ambiguity gate (R4): >1 DISTINCT target (owner+descriptor) for a name#arity in the
            // over-unioned enumeration is ambiguous to the name#arity anchor → skip it.
            Map<String, java.util.Set<String>> distinctTargetsBySignature = new LinkedHashMap<>();
            for (io.effective.retrieval.javaparse.spi.LambdaCallFacts f : facts) {
                distinctTargetsBySignature.computeIfAbsent(f.name() + "#" + f.arity(),
                        key -> new java.util.LinkedHashSet<>()).add(f.declaringOwnerFqn() + " " + f.descriptor());
            }
            // Unconsumed ranged lambda-body candidate nodes in THIS enclosing member, grouped by name#arity.
            Map<String, List<MethodCallExpr>> candidatesBySignature = new LinkedHashMap<>();
            for (MethodCallExpr call : lambdaCallsByEnclosing.get(sourceId)) {
                if (call.getRange().isEmpty() || ledger.isLambdaConsumed(call)) {
                    continue;
                }
                candidatesBySignature.computeIfAbsent(
                        call.getNameAsString() + "#" + call.getArguments().size(), key -> new ArrayList<>()).add(call);
            }
            if (candidatesBySignature.isEmpty()) {
                continue;
            }
            java.util.Set<String> alreadyEdged = ledger.emittedTargets(sourceId);
            for (io.effective.retrieval.javaparse.spi.LambdaCallFacts f : facts) {
                String signature = f.name() + "#" + f.arity();
                if (distinctTargetsBySignature.get(signature).size() != 1) {
                    continue; // R4: ambiguous over-union for this name#arity → skip.
                }
                List<MethodCallExpr> candidates = candidatesBySignature.get(signature);
                if (candidates == null || candidates.size() != 1) {
                    continue; // single-unconsumed-node gate: 0 (synthetic/consumed/none) or >1 (ambiguous) → skip.
                }
                Optional<CallSiteRetargeter.BroadTarget> target = retargeter.resolveLambdaTarget(f);
                if (target.isEmpty() || alreadyEdged.contains(target.get().targetId())) {
                    continue; // external/unmapped (silent), or already edged from this member.
                }
                MethodCallExpr node = candidates.get(0);
                JavaCallEvidenceFactory.CallSite callSite = new JavaCallEvidenceFactory.CallSite(node, sourcePath,
                        node.toString().replaceAll("\\s+", " "));
                JavaCallResolver.Resolution resolution = JavaCallResolver.Resolution.minted(sourceId,
                        target.get().targetId(), "method", target.get().reason(),
                        "Minted from bytecode ground truth via lambda-body enumeration; the call lives in a lambda");
                links.add(evidenceFactory.link(resolution, callSite, generationId));
                ledger.recordLambdaEmit(sourceId, target.get().targetId(), node);
                emitLambdaMintDiagnostic(context, sourcePath, generationId, entry.getValue(),
                        target.get().targetId(), node);
            }
        }
    }

    private void emitLambdaMintDiagnostic(LinkContext context, String sourcePath, String generationId,
            CallSiteRetargeter.CallerIdentity caller, String targetId, MethodCallExpr node) {
        Integer line = node.getRange().map(range -> range.begin.line).orElse(null);
        String message = "Minted calls edge via lambda-body enumeration: " + caller.ownerFqn() + "#"
                + caller.name() + " → " + targetId + " (call lives inside a lambda).";
        // Feature 338: `line` is the range's BEGIN line repeated; the real end line was available and
        // discarded, so the recorded pair only starts the fact, it does not bound it.
        Evidence evidence = new Evidence(PRODUCER, sourcePath, line, line,
                node.toString().replaceAll("\\s+", " "), message, Confidence.INFERRED,
                EvidencePrecision.PARTIAL_LINE);
        context.emitBudgeted(new Diagnostic(JavaExtractionDiagnosticCodes.CALL_MINTED_LAMBDA,
                DiagnosticSeverity.INFO, message, List.of(), sourcePath, List.of(evidence),
                "Bytecode-confirmed lambda-body call resolution.", generationId, PRODUCER,
                Map.of("caller", caller.ownerFqn() + "#" + caller.name(), "target", targetId)));
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, Path projectRoot, Path path,
                                  String action, String generationId, Map<String, Object> details) {
        String sourcePath = JavaSourceRootResolver.relativize(projectRoot, path);
        // Feature 338: a file-scoped extraction diagnostic — the path is real, no line exists.
        Evidence evidence = new Evidence(PRODUCER, sourcePath, null, null, code, message, Confidence.HEURISTIC,
                EvidencePrecision.FILE_LEVEL);
        Map<String, Object> mergedDetails = new LinkedHashMap<>(details);
        String legacyCode = legacyCode(code);
        if (legacyCode != null) {
            mergedDetails.put("legacyCode", legacyCode);
        }
        return new Diagnostic(code, severity, message, List.of(), sourcePath, List.of(evidence),
                action, generationId, PRODUCER, Map.copyOf(mergedDetails));
    }

    private String legacyCode(String code) {
        if (JavaExtractionDiagnosticCodes.PARSE_FAILURE.equals(code)) {
            return "java.parse_failure";
        }
        if (JavaExtractionDiagnosticCodes.READ_FAILURE.equals(code)) {
            return "java.read_failure";
        }
        return null;
    }

    private Optional<Integer> lineStart(Node node) {
        return node.getRange().map(range -> range.begin.line);
    }

    private Optional<Integer> lineEnd(Node node) {
        return node.getRange().map(range -> range.end.line);
    }

    static String parameterTypeForSignature(Parameter parameter) {
        String type = JavaCallProjectIndex.normalizeType(parameter.getType().asString());
        return parameter.isVarArgs() ? type + "..." : type;
    }

    private String snippet(SimpleName name, int argumentCount) {
        return name.asString() + "(" + ".".repeat(Math.min(argumentCount, 3)) + ")";
    }

}
