package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/** Refine an ambiguous bucket only when every argument is an identity conversion. */
final class PrimitiveOverload {
    private PrimitiveOverload() { }

    static Optional<Artifact> match(MethodCallExpr call, String owner, List<Artifact> candidates,
                                    JavaCallResolver resolver, JavaCallResolver.FileContext context,
                                    Consumer<String> keys) {
        if (call == null || call.getArguments().isEmpty() || call.getTypeArguments().isPresent()
                || call.getScope().filter(Expression::isNameExpr).isEmpty()) {
            return Optional.empty();
        }
        List<String> types = new ArrayList<>();
        for (Expression arg : call.getArguments()) {
            String type = primitive(arg);
            if (type.isEmpty()) {
                return Optional.empty();
            }
            types.add(type);
        }
        if (!localReceiver(call, owner, resolver, context, keys)) {
            return Optional.empty();
        }
        // Capture even absent signatures. An equal-arity edit need not change bucket cardinality.
        keys.accept(JavaResolutionKeys.publicSignature(owner, call.getNameAsString(), types));
        var matches = candidates.stream().filter(a -> "public".equals(a.fields().get(JavaArtifactFields.VISIBILITY))
                && types.equals(a.fields().get(JavaArtifactFields.PARAMETER_TYPES))).toList();
        return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
    }

    private static String primitive(Expression arg) {
        if (arg instanceof UnaryExpr unary) {
            var operand = unary.getExpression();
            if ((unary.getOperator() != UnaryExpr.Operator.MINUS && unary.getOperator() != UnaryExpr.Operator.PLUS)
                    || !(operand.isIntegerLiteralExpr() || operand.isLongLiteralExpr()
                    || operand.isDoubleLiteralExpr())) return "";
            arg = operand;
        }
        if (arg.isBooleanLiteralExpr()) return "boolean";
        if (arg.isIntegerLiteralExpr()) return "int";
        if (arg.isLongLiteralExpr()) return "long";
        if (arg.isCharLiteralExpr()) return "char";
        if (arg.isDoubleLiteralExpr()) {
            String raw = arg.asDoubleLiteralExpr().getValue();
            return raw.endsWith("f") || raw.endsWith("F") ? "float" : "double";
        }
        if (arg.isCastExpr() && arg.asCastExpr().getType().isPrimitiveType()) {
            return arg.asCastExpr().getType().asPrimitiveType().getType().asString();
        }
        return "";
    }

    private static boolean localReceiver(MethodCallExpr call, String owner, JavaCallResolver resolver,
                                         JavaCallResolver.FileContext context, Consumer<String> keys) {
        MethodDeclaration method = call.findAncestor(MethodDeclaration.class).orElse(null);
        if (method == null || method.getBody().isEmpty() || !method.getTypeParameters().isEmpty()
                || !(method.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration caller)
                || !(caller.getParentNode().orElse(null) instanceof CompilationUnit unit)
                || caller.isInterface() || !caller.getTypeParameters().isEmpty()
                || !caller.getExtendedTypes().isEmpty() || !caller.getImplementedTypes().isEmpty()) {
            return false;
        }
        // A nested type or anonymous body can supply an unrelated receiver with the same spelling.
        var body = method.getBody().orElseThrow();
        Node child = call;
        while (child.getParentNode().orElse(null) != body) {
            if (child instanceof TypeDeclaration<?> || child instanceof ObjectCreationExpr
                    || child.getParentNode().isEmpty()) return false;
            child = child.getParentNode().orElseThrow();
        }
        String variable = call.getScope().orElseThrow().asNameExpr().getNameAsString();
        for (var statement : body.getStatements()) {
            if (statement == child) break;
            if (statement.isLocalClassDeclarationStmt() || statement.isLocalRecordDeclarationStmt()) return false;
            if (!statement.isExpressionStmt()) continue;
            var expression = statement.asExpressionStmt().getExpression();
            if (!expression.isVariableDeclarationExpr()) continue;
            for (var local : expression.asVariableDeclarationExpr().getVariables()) {
                if (!local.getNameAsString().equals(variable)) continue;
                if (!local.getType().isClassOrInterfaceType()) return false;
                var type = local.getType().asClassOrInterfaceType();
                String name = type.getNameAsString();
                if (type.getScope().isPresent() || type.getTypeArguments().isPresent()
                        || unit.getImports().stream().anyMatch(i -> i.isStatic()
                        && (i.isAsterisk() || i.getName().getIdentifier().equals(name)))) return false;
                var match = resolver.resolveTypeTiered(name, context, keys, false);
                if (!(match.tier() == JavaCallResolver.Tier.SINGLE_IMPORT
                        || match.tier() == JavaCallResolver.Tier.PACKAGE)
                        || !match.candidates().equals(List.of(owner))) return false;
                var artifact = resolver.index().type(owner).orElseThrow();
                keys.accept(JavaResolutionKeys.kind(artifact));
                return artifact.kind().equals("java.class");
            }
        }
        return false;
    }
}
