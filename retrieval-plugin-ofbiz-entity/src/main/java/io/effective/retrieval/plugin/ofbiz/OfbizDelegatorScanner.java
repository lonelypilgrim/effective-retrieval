package io.effective.retrieval.plugin.ofbiz;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import io.effective.retrieval.core.api.model.ArtifactIds;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Feature 256 — the SINGLE shared JavaParser AST visitor (plan §4b). Walks {@code .java} source
 * for delegator/EntityQuery call sites and returns a {@link ResolvedCall} per relevant call.
 * Consumed by BOTH the artifact-phase salvage pre-scan (node mint) and the link phase (edges +
 * diagnostics) so node ids and edge target ids are byte-identical (INV-1).
 *
 * <p>The enclosing {@code java.method} id is reconstructed from the AST with param-type
 * normalization byte-matching {@code JavaDeclarationArtifactFactory.parameterTypeForSignature}
 * (= {@code normalizeType(getType().asString())} + {@code "..."} for varargs) so the link
 * {@code sourceId} resolves to a real {@code java.method} node (risk #1 / SC-002 / SC-012).
 *
 * <p><b>v1 scope note:</b> the {@code EntityQuery} fluent form is recognized only for the
 * import-shortened {@code EntityQuery.use(delegator).from("…")} idiom (the canonical OFBiz style).
 * A fully-qualified {@code org.apache.ofbiz.entity.util.EntityQuery.use(...)} invocation is NOT
 * matched (honest silence rather than a fabricated edge); broadening to qualified forms is a
 * deliberate future extension, not a v1 regression.
 */
public final class OfbizDelegatorScanner {

    private static final ParserConfiguration PARSER_CONFIGURATION = new ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17);

    /**
     * The classification of one delegator/EntityQuery call site.
     *
     * @param enclosingMethodId the AST-reconstructed enclosing {@code java.method} id
     *                          ({@code null} when the call is not inside a method body → skipped)
     * @param methodName        the called method name
     * @param linkType          {@code reads} or {@code writes}
     * @param entityName        the literal entity-name argument ({@code null} when non-literal)
     * @param isLiteral         whether the entity-name arg was a string literal
     * @param sourcePath        the project-root-relative call-site path
     * @param line              the 1-based call-site line
     * @param fragment          the normalized call-site snippet for evidence
     */
    public record ResolvedCall(
            String enclosingMethodId,
            String methodName,
            String linkType,
            String entityName,
            boolean isLiteral,
            String sourcePath,
            int line,
            String fragment) {
    }

    private OfbizDelegatorScanner() {
    }

    /**
     * Walk every accepted {@code .java} file under {@code projectRoot} and return the relevant
     * delegator/EntityQuery call sites (reads/writes only; value-taking, getRelated, non-delegator
     * receivers are dropped silently). Calls outside a method body are dropped (no anchor).
     */
    public static List<ResolvedCall> scan(Path projectRoot, Predicate<String> accept) {
        List<ResolvedCall> calls = new ArrayList<>();
        for (Path file : javaFiles(projectRoot, accept)) {
            scanFile(projectRoot, file, calls);
        }
        return List.copyOf(calls);
    }

    private static void scanFile(Path projectRoot, Path file, List<ResolvedCall> calls) {
        CompilationUnit unit;
        try {
            ParseResult<CompilationUnit> result = new JavaParser(PARSER_CONFIGURATION).parse(file);
            if (!result.isSuccessful() || result.getResult().isEmpty()) {
                return;
            }
            unit = result.getResult().orElseThrow();
        } catch (IOException | RuntimeException ex) {
            // Never crash the index on one unparseable/odd source file.
            return;
        }
        String packageName = unit.getPackageDeclaration()
                .map(declaration -> declaration.getName().asString()).orElse("");
        String sourcePath = OfbizEntityDiscovery.relativize(projectRoot, file);
        try {
            for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
                resolveCall(call, packageName, sourcePath).ifPresent(calls::add);
            }
        } catch (RuntimeException ex) {
            // defensive: a single odd node never aborts the whole walk.
        }
    }

    private static Optional<ResolvedCall> resolveCall(MethodCallExpr call, String packageName,
            String sourcePath) {
        String methodName = call.getNameAsString();
        boolean entityQueryFrom = "from".equals(methodName) && isEntityQueryFrom(call);

        String linkType;
        if (entityQueryFrom) {
            linkType = "reads";
        } else {
            OfbizDelegatorMethods.Kind kind = OfbizDelegatorMethods.classify(methodName);
            if (kind == OfbizDelegatorMethods.Kind.EXCLUDED) {
                return Optional.empty(); // value-taking, getRelated, or unknown → honest silence.
            }
            // Receiver gate: a plain delegator-typed reference (FR-007). Non-delegator → silence.
            if (!isDelegatorReceiver(call)) {
                return Optional.empty();
            }
            linkType = kind == OfbizDelegatorMethods.Kind.READS ? "reads" : "writes";
        }

        // The call MUST be inside a method body (the edge source is a java.method). A constructor /
        // field-initializer call has no java.method to anchor to → skip (out of v1 scope).
        Optional<String> sourceId = enclosingMethodId(call, packageName);
        if (sourceId.isEmpty()) {
            return Optional.empty();
        }

        int line = call.getBegin().map(p -> p.line).orElse(1);
        String fragment = call.toString().replaceAll("\\s+", " ");

        Optional<String> literal = firstStringLiteral(call);
        if (literal.isEmpty()) {
            // Non-literal entity-name on a recognized delegator/EntityQuery call → unresolved (the link
            // phase emits the budgeted unresolved_entity_name; the pre-scan ignores it).
            return Optional.of(new ResolvedCall(sourceId.get(), methodName, linkType, null, false,
                    sourcePath, line, fragment));
        }
        return Optional.of(new ResolvedCall(sourceId.get(), methodName, linkType, literal.get(), true,
                sourcePath, line, fragment));
    }

    /** {@code EntityQuery.use(delegator).from("…")}: the {@code from} call's scope is {@code use(...)}
     * whose scope is the {@code EntityQuery} type reference AND whose single argument is a
     * delegator-typed reference (the FR-007 receiver gate applied to the fluent form — a
     * {@code EntityQuery.use(someOther).from("…")} must stay honestly silent). */
    private static boolean isEntityQueryFrom(MethodCallExpr fromCall) {
        Optional<Expression> scope = fromCall.getScope();
        if (scope.isEmpty() || !(scope.get() instanceof MethodCallExpr useCall)) {
            return false;
        }
        if (!"use".equals(useCall.getNameAsString())) {
            return false;
        }
        boolean entityQueryRoot = useCall.getScope()
                .map(s -> s instanceof NameExpr name && "EntityQuery".equals(name.getNameAsString()))
                .orElse(false);
        if (!entityQueryRoot) {
            return false;
        }
        // FR-007: the use(...) argument MUST be a delegator-typed reference (parity with the plain
        // delegator-receiver gate). EntityQuery.use(nonDelegator) → honest silence.
        if (useCall.getArguments().size() != 1) {
            return false;
        }
        return isDelegatorExpression(useCall.getArgument(0));
    }

    /** A plain delegator-typed receiver: a {@code NameExpr}/field-access named like a delegator. */
    private static boolean isDelegatorReceiver(MethodCallExpr call) {
        Optional<Expression> scope = call.getScope();
        if (scope.isEmpty()) {
            return false; // an unqualified call is not a delegator call.
        }
        return isDelegatorExpression(scope.get());
    }

    /** Whether an expression names a delegator reference (a {@code NameExpr} or {@code this.delegator}
     * field access whose simple name is/ends-with {@code delegator}). */
    private static boolean isDelegatorExpression(Expression expression) {
        if (expression instanceof NameExpr name) {
            return isDelegatorName(name.getNameAsString());
        }
        if (expression instanceof com.github.javaparser.ast.expr.FieldAccessExpr field) {
            return isDelegatorName(field.getNameAsString());
        }
        return false;
    }

    private static boolean isDelegatorName(String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.equals("delegator") || lower.endsWith("delegator");
    }

    /** The first {@code StringLiteralExpr} argument's value, if the first arg is a literal. */
    private static Optional<String> firstStringLiteral(MethodCallExpr call) {
        if (call.getArguments().isEmpty()) {
            return Optional.empty();
        }
        Expression first = call.getArgument(0);
        if (first instanceof StringLiteralExpr literal) {
            return Optional.of(literal.asString());
        }
        return Optional.empty();
    }

    /**
     * Reconstruct the enclosing {@code java.method} id from the AST, byte-matching the canonical
     * java-source producer's param normalization. Returns empty when the call is not inside a method
     * body (constructor body / field initializer → no java.method anchor).
     */
    private static Optional<String> enclosingMethodId(MethodCallExpr call, String packageName) {
        Optional<MethodDeclaration> method = call.findAncestor(MethodDeclaration.class);
        if (method.isEmpty()) {
            return Optional.empty();
        }
        Optional<TypeDeclaration> rawType = call.findAncestor(TypeDeclaration.class);
        if (rawType.isEmpty()) {
            return Optional.empty();
        }
        String fqcn = qualifiedTypeName((TypeDeclaration<?>) rawType.get(), packageName);
        List<String> paramTypes = method.get().getParameters().stream()
                .map(OfbizDelegatorScanner::parameterTypeForSignature)
                .toList();
        return Optional.of(ArtifactIds.javaMethod(fqcn, method.get().getNameAsString(), paramTypes));
    }

    /** Byte-matches {@code JavaDeclarationArtifactFactory.parameterTypeForSignature}. */
    private static String parameterTypeForSignature(Parameter parameter) {
        String type = normalizeType(parameter.getType().asString());
        return parameter.isVarArgs() ? type + "..." : type;
    }

    /** Byte-matches {@code JavaDeclarationArtifactFactory.normalizeType}. */
    private static String normalizeType(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ");
    }

    /**
     * Byte-matches the FQCN walk in {@code JavaCallLinkExtractor.qualifiedTypeName} (published as
     * {@code JavaTypeNames.qualifiedName}; this plugin does not depend on java-source, so it mirrors it). Feature
     * 519: every enclosing type declaration contributes, through method bodies, initializers and anonymous bodies,
     * so a delegator call in a local class {@code Local} in {@code pkg.Outer} is sourced at
     * {@code pkg.Outer.Local}, the id java-source mints.
     */
    private static String qualifiedTypeName(TypeDeclaration<?> type, String packageName) {
        List<String> names = new ArrayList<>();
        for (Node current = type; current != null; current = current.getParentNode().orElse(null)) {
            if (current instanceof TypeDeclaration<?> declaration) {
                names.add(0, declaration.getNameAsString());
            }
        }
        String joined = String.join(".", names);
        return packageName == null || packageName.isBlank() ? joined : packageName + "." + joined;
    }

    private static List<Path> javaFiles(Path projectRoot, Predicate<String> accept) {
        if (!Files.isDirectory(projectRoot)) {
            return List.of();
        }
        try (var stream = Files.walk(projectRoot)) {
            return stream.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> {
                        String relative = OfbizEntityDiscovery.relativize(projectRoot, path);
                        return !relative.contains("/target/") && !relative.startsWith("target/");
                    })
                    .filter(path -> accept.test(OfbizEntityDiscovery.relativize(projectRoot, path)))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
