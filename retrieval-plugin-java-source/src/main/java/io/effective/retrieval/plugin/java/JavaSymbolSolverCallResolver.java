package io.effective.retrieval.plugin.java;

import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedParameterDeclaration;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Feature 089 — the OPT-IN (default-OFF) no-build symbol-resolution lane.
 *
 * <p>Builds a {@link CombinedTypeSolver} = {@link ReflectionTypeSolver}(false) (JDK on the running JVM)
 * + a {@link JavaParserTypeSolver} per configured Java source root (+ an optional {@link JarTypeSolver}
 * over discovered dependency jars), wraps it in a {@link JavaSymbolSolver} for the parser, and resolves
 * {@link MethodCallExpr}/{@link ObjectCreationExpr} to project-local {@code java.method}/
 * {@code java.constructor} artifact ids.
 *
 * <p>Mapping is id-format faithful: the solver yields a declaring-type FQN + member name + resolved
 * parameter types; we then pick the matching project artifact (which carries the canonical
 * source-written signature) from {@link JavaCallProjectIndex} so emitted ids equal the project ids.
 *
 * <p>CG2 (Feature 274): the Feature-064 single-implementor redirect this lane formerly re-applied is
 * RETIRED — the {@code calls} edge attaches to the statically-typed (interface) method the solver
 * resolves, matching Moderne static semantics; polymorphic reach is a query-time union concern.
 * Feature 084 honesty is preserved: an unresolvable receiver yields
 * an {@link Outcome} carrying no resolution (the extractor emits the matching honest diagnostic, never a
 * silent drop). A conservative ambiguity guard suppresses the link (and signals
 * {@code java.ambiguous_call_reference}) when the resolved declaring type's simple name is shared by
 * more than one project-local type.
 */
final class JavaSymbolSolverCallResolver {

    private final JavaCallProjectIndex index;

    JavaSymbolSolverCallResolver(JavaCallProjectIndex index) {
        this.index = index;
    }

    /**
     * Build a parser configuration whose symbol resolver is backed by a {@link CombinedTypeSolver} over
     * the JDK + the given source roots (+ optional dependency jars). Deterministic: solvers added in the
     * caller-provided order; resolution is pure over source.
     *
     * <p>CG4 (Feature 276): the language {@code level} is now CALLER-SUPPLIED — the caller passes the
     * run's resolved language level (from the central {@code JavaLanguageLevelResolver} via
     * {@code ParseService.forRun(context).resolvedLevel()}), so the SS lane parses at the SAME level as
     * the primary lane instead of a hardcoded {@code JAVA_17}. This stops the SS lane silently dropping
     * post-17 syntax (e.g. Java-21 {@code switch} patterns). The level flows from the resolver seam; no
     * hardcoded level remains here.
     */
    static ParserConfiguration parserConfiguration(List<Path> sourceRoots, List<Path> dependencyJars,
            ParserConfiguration.LanguageLevel level) {
        CombinedTypeSolver typeSolver = new CombinedTypeSolver();
        typeSolver.add(new ReflectionTypeSolver(false));
        for (Path root : sourceRoots) {
            typeSolver.add(new JavaParserTypeSolver(root));
        }
        for (Path jar : dependencyJars) {
            try {
                typeSolver.add(new JarTypeSolver(jar));
            } catch (Exception ex) {
                // A bad jar must not break the lane; skip it (the JDK + source solvers still apply).
            }
        }
        return new ParserConfiguration()
                .setLanguageLevel(level)
                .setSymbolResolver(new JavaSymbolSolver(typeSolver));
    }

    /** Resolve a method call. {@code sourceId} is the enclosing-declaration artifact id. */
    Outcome resolveMethod(MethodCallExpr call, String sourceId) {
        ResolvedMethodDeclaration resolved;
        try {
            resolved = call.resolve();
        } catch (RuntimeException ex) {
            return unresolved(receiverText(call.getScope().orElse(null)));
        }
        String declaringTypeFqn;
        String methodName;
        List<String> resolvedParamTypes;
        try {
            declaringTypeFqn = resolved.declaringType().getQualifiedName();
            methodName = resolved.getName();
            resolvedParamTypes = resolvedParamTypes(resolved);
        } catch (RuntimeException ex) {
            return unresolved(receiverText(call.getScope().orElse(null)));
        }
        if (!index.type(declaringTypeFqn).isPresent()) {
            // Resolved to a member of a non-project type (JDK / external supertype / dependency jar).
            return external();
        }
        // Conservative ambiguity guard (FR-009): refuse to attribute when the resolved declaring type's
        // simple name is shared by more than one project-local type.
        if (index.typesBySimpleName(JavaCallProjectIndex.simpleName(declaringTypeFqn)).size() > 1) {
            return ambiguous(declaringTypeFqn);
        }
        // CG2 (Feature 274, FR-002): the Feature-064 single-implementor redirect is RETIRED. The solver
        // resolved the call to the statically-typed declaring type's method; we attach the `calls` edge to
        // THAT (interface) method as the static target — no redirect to the concrete implementor.
        Optional<Artifact> target = pickMethod(declaringTypeFqn, methodName, resolvedParamTypes);
        return target.map(artifact -> resolution(solverResolution(sourceId, artifact.id(), "method")))
                .orElseGet(() -> unresolved(receiverText(call.getScope().orElse(null))));
    }

    /** Resolve a constructor call. */
    Outcome resolveConstructor(ObjectCreationExpr call, String sourceId) {
        ResolvedConstructorDeclaration resolved;
        try {
            resolved = call.resolve();
        } catch (RuntimeException ex) {
            return unresolved(call.getType().getNameWithScope());
        }
        String declaringTypeFqn;
        List<String> resolvedParamTypes;
        try {
            declaringTypeFqn = resolved.declaringType().getQualifiedName();
            resolvedParamTypes = resolvedConstructorParamTypes(resolved);
        } catch (RuntimeException ex) {
            return unresolved(call.getType().getNameWithScope());
        }
        if (!index.type(declaringTypeFqn).isPresent()) {
            return external();
        }
        if (index.typesBySimpleName(JavaCallProjectIndex.simpleName(declaringTypeFqn)).size() > 1) {
            return ambiguous(declaringTypeFqn);
        }
        Optional<Artifact> target = pickConstructor(declaringTypeFqn, resolvedParamTypes);
        return target.map(artifact -> resolution(solverResolution(sourceId, artifact.id(), "constructor")))
                .orElseGet(() -> unresolved(call.getType().getNameWithScope()));
    }

    private Optional<Artifact> pickMethod(String declaringTypeFqn, String methodName,
            List<String> resolvedParamTypes) {
        List<Artifact> candidates = index.methodCandidates(declaringTypeFqn, methodName);
        return pickByParamTypes(candidates, resolvedParamTypes);
    }

    private Optional<Artifact> pickConstructor(String declaringTypeFqn, List<String> resolvedParamTypes) {
        List<Artifact> candidates = index.constructorCandidates(declaringTypeFqn);
        return pickByParamTypes(candidates, resolvedParamTypes);
    }

    /**
     * Pick the project artifact whose DECLARED parameter types match the solver's resolved parameter
     * types by arity then simple-name comparison (so {@code java.lang.String}↔{@code String},
     * {@code T}↔{@code T}, {@code int}↔{@code int}). The match is on the artifact's source-written
     * signature, guaranteeing the emitted id equals the project artifact id.
     */
    private Optional<Artifact> pickByParamTypes(List<Artifact> candidates, List<String> resolvedParamTypes) {
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        List<Artifact> byArity = candidates.stream()
                .filter(c -> JavaCallProjectIndex.parameterCount(c) == resolvedParamTypes.size())
                .toList();
        if (byArity.isEmpty()) {
            return Optional.empty();
        }
        if (byArity.size() == 1) {
            return Optional.of(byArity.get(0));
        }
        List<String> wantSimple = resolvedParamTypes.stream().map(JavaSymbolSolverCallResolver::simpleParam).toList();
        List<Artifact> bySignature = byArity.stream()
                .filter(c -> declaredParamSimpleNames(c).equals(wantSimple))
                .toList();
        return bySignature.size() == 1 ? Optional.of(bySignature.get(0)) : Optional.empty();
    }

    private static List<String> declaredParamSimpleNames(Artifact artifact) {
        // The artifact id ends with #name(p1,p2,...); the project stores source-written param types.
        String id = artifact.id();
        int open = id.lastIndexOf('(');
        int close = id.lastIndexOf(')');
        if (open < 0 || close <= open) {
            return List.of();
        }
        String inner = id.substring(open + 1, close).trim();
        if (inner.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String part : inner.split(",", -1)) {
            out.add(simpleParam(part.trim()));
        }
        return out;
    }

    private static String simpleParam(String type) {
        return JavaCallProjectIndex.simpleName(JavaCallProjectIndex.eraseGenericArguments(type));
    }

    private static List<String> resolvedParamTypes(ResolvedMethodDeclaration declaration) {
        List<String> types = new ArrayList<>();
        for (int i = 0; i < declaration.getNumberOfParams(); i++) {
            types.add(describeParam(declaration.getParam(i)));
        }
        return types;
    }

    private static List<String> resolvedConstructorParamTypes(ResolvedConstructorDeclaration declaration) {
        List<String> types = new ArrayList<>();
        for (int i = 0; i < declaration.getNumberOfParams(); i++) {
            types.add(describeParam(declaration.getParam(i)));
        }
        return types;
    }

    private static String describeParam(ResolvedParameterDeclaration param) {
        try {
            return param.describeType();
        } catch (RuntimeException ex) {
            return "?";
        }
    }

    private static String receiverText(Expression scope) {
        return scope == null ? "" : scope.toString().replaceAll("\\s+", " ");
    }

    // ---- outcome constructors --------------------------------------------------------------------

    private JavaCallResolver.Resolution solverResolution(String sourceId, String targetId, String callKind) {
        return new JavaCallResolver.Resolution(JavaCallResolver.State.EXACT_MEMBER, sourceId, targetId,
                Confidence.INFERRED, "Resolved Java " + callKind + " call via symbol solver",
                "Call expression resolved to project-local " + callKind + " via symbol solver", callKind,
                "symbol-solver", "symbol-solver resolution", List.of(), 1, List.of(targetId));
    }

    private static Outcome resolution(JavaCallResolver.Resolution resolution) {
        return new Outcome(Kind.RESOLVED, resolution, null, null);
    }

    private static Outcome unresolved(String receiver) {
        return new Outcome(Kind.UNRESOLVED_RECEIVER, null, receiver, null);
    }

    private static Outcome external() {
        return new Outcome(Kind.EXTERNAL, null, null, null);
    }

    private static Outcome ambiguous(String declaringTypeFqn) {
        return new Outcome(Kind.AMBIGUOUS, null, null, declaringTypeFqn);
    }

    enum Kind {
        RESOLVED, UNRESOLVED_RECEIVER, EXTERNAL, AMBIGUOUS
    }

    /**
     * The result of one symbol-solver resolution. RESOLVED carries a {@link JavaCallResolver.Resolution}
     * (link to emit); the others carry the data the extractor needs to emit the matching feature-084
     * honesty diagnostic with NO link.
     */
    record Outcome(Kind kind, JavaCallResolver.Resolution resolution, String receiver, String ambiguousType) {
        boolean emitsLink() {
            return kind == Kind.RESOLVED;
        }
    }
}
