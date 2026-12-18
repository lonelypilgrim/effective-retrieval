package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import io.effective.retrieval.core.api.model.Artifact;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/** Exact T.send(n) or return T.send(n) at method entry. No argument conversions. */
final class StaticParameterOverload {
    private StaticParameterOverload() { }

    static Optional<Artifact> match(MethodCallExpr call, String owner, List<Artifact> candidates,
                                    JavaCallResolver resolver, JavaCallResolver.FileContext context,
                                    Consumer<String> keys) {
        if (call == null || call.getArguments().size() != 1 || !call.getArgument(0).isNameExpr()
                || call.getTypeArguments().isPresent() || call.getScope().filter(e -> e.isNameExpr()).isEmpty()
                || candidates.stream().anyMatch(a -> JavaCallProjectIndex.parameterCount(a) != 1)) {
            return Optional.empty();
        }
        var statement = call.getParentNode().orElse(null);
        if (!(statement instanceof ReturnStmt || statement instanceof ExpressionStmt)) return Optional.empty();
        var method = call.findAncestor(MethodDeclaration.class).orElse(null);
        // No intervening lexical binders (locals, patterns, lambdas or nested calls).
        if (method == null || method.getBody().filter(b -> !b.getStatements().isEmpty()
                && b.getStatement(0) == statement).isEmpty() || !method.getTypeParameters().isEmpty()
                || !(method.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration caller)
                || !(caller.getParentNode().orElse(null) instanceof CompilationUnit unit)
                || caller.isInterface() || !caller.getExtendedTypes().isEmpty()
                || !caller.getImplementedTypes().isEmpty() || !caller.getTypeParameters().isEmpty()
                || unit.getImports().stream().anyMatch(i -> i.isStatic())) return Optional.empty();

        // One line-based proof cannot identify two statements sharing the invocation line.
        var statements = method.getBody().orElseThrow().getStatements();
        if (call.getRange().isEmpty() || statements.size() > 1 && statements.get(1).getBegin()
                .filter(pos -> pos.line > call.getRange().orElseThrow().end.line).isEmpty()) {
            return Optional.empty();
        }
        String qualifier = call.getScope().orElseThrow().asNameExpr().getNameAsString();
        if (caller.getNameAsString().equals(qualifier) || caller.getFieldByName(qualifier).isPresent()
                || method.getParameterByName(qualifier).isPresent()) return Optional.empty();
        String argument = call.getArgument(0).asNameExpr().getNameAsString();
        var parameter = method.getParameterByName(argument).orElse(null);
        if (parameter == null || parameter.isVarArgs() || !parameter.getType().isPrimitiveType()) {
            return Optional.empty();
        }
        var tier = resolver.resolveTypeTiered(qualifier, context, keys, false);
        if (tier.tier() != JavaCallResolver.Tier.PACKAGE || !tier.candidates().equals(List.of(owner))) {
            return Optional.empty();
        }
        var types = resolver.index().typesBySimpleName(qualifier).stream()
                .filter(a -> owner.equals(a.qualifiedName())).toList();
        if (types.size() != 1) return Optional.empty();
        Artifact type = types.getFirst();
        keys.accept(JavaResolutionKeys.kind(type));
        if (!type.kind().equals("java.class")
                || !context.packageName().equals(type.fields().get(JavaArtifactFields.PACKAGE_NAME))) {
            return Optional.empty();
        }
        String primitive = parameter.getType().asPrimitiveType().getType().asString();
        // A static-only edit leaves the ordinary public-signature and arity keys unchanged.
        keys.accept(JavaResolutionKeys.staticSignature(owner, call.getNameAsString(), primitive));
        String id = "java.method:" + owner + "#" + call.getNameAsString() + "(" + primitive + ")";
        var exact = candidates.stream().filter(a -> id.equals(a.id())).toList();
        if (exact.size() != 1) return Optional.empty();
        Artifact target = exact.getFirst();
        var fields = target.fields();
        if (!type.sourceLocation().equals(target.sourceLocation())
                || !"public".equals(fields.get(JavaArtifactFields.VISIBILITY))
                || !List.of(primitive).equals(fields.get(JavaArtifactFields.PARAMETER_TYPES))
                || !(fields.get(JavaArtifactFields.MODIFIERS) instanceof List<?> mods)
                || !mods.contains("static")) return Optional.empty();
        return Optional.of(target);
    }
}
