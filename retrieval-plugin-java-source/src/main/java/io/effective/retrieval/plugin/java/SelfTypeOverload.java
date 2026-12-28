package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.Statement;
import io.effective.retrieval.core.api.model.Artifact;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/** Identity conversion from an explicit local T to T wins over widening to Object. */
final class SelfTypeOverload {
    private SelfTypeOverload() { }

    static Optional<Artifact> match(MethodCallExpr call, String owner, List<Artifact> candidates,
                                    JavaCallProjectIndex index, JavaCallResolver.FileContext context,
                                    Consumer<String> keys) {
        if (call == null || candidates.size() != 2 || call.getArguments().size() != 1
                || !call.getArgument(0).isNameExpr() || call.getTypeArguments().isPresent()
                || call.getScope().filter(e -> e.isNameExpr()).isEmpty()) return Optional.empty();
        String simple = JavaCallProjectIndex.simpleName(owner);
        if (!owner.equals(context.packageName() + "." + simple) || !locals(call, simple)) return Optional.empty();

        keys.accept(JavaResolutionKeys.simpleName(simple));
        keys.accept(JavaResolutionKeys.simpleName("Object"));
        var types = index.typesBySimpleName(simple);
        if (types.size() != 1 || !owner.equals(types.getFirst().qualifiedName())
                || !index.typesBySimpleName("Object").isEmpty()) return Optional.empty();
        Artifact type = types.getFirst();
        String prefix = "java.method:" + owner + "#" + call.getNameAsString() + "(";
        String self = prefix + simple + ")";
        String broad = prefix + "Object)";
        for (var id : List.of("java.class:" + owner, self, broad)) keys.accept(JavaResolutionKeys.selfType(id));
        keys.accept(JavaResolutionKeys.supertypes(type));
        JavaResolutionKeys.scope(type).ifPresent(keys);
        if (!eligible(type) || !type.kind().equals("java.class")
                || !safeParents(type, index, keys)
                || candidates.stream().anyMatch(a -> !type.sourceLocation().equals(a.sourceLocation()) || !eligible(a))
                || candidates.stream().noneMatch(a -> a.id().equals(broad))) return Optional.empty();
        return candidates.stream().filter(a -> a.id().equals(self)).findFirst();
    }

    // Only eligible declarations contribute a key. This catches loss of eligibility at unchanged arity.
    static boolean eligible(Artifact a) {
        var f = a.fields();
        if (!"public".equals(f.get(JavaArtifactFields.VISIBILITY))
                || !List.of().equals(f.get(JavaArtifactFields.TYPE_PARAMETERS))) return false;
        if (a.kind().equals("java.class")) {
            return f.get(JavaArtifactFields.IMPORTS) instanceof Map<?, ?> imports
                    && List.of().equals(imports.get("wildcard"))
                    && imports.get("normal") instanceof List<?> normal
                    && List.of().equals(imports.get("static"))
                    && normal.stream().noneMatch(i -> i.toString().endsWith(".Object"));
        }
        if (!a.kind().equals("java.method") || !Boolean.FALSE.equals(f.get(JavaArtifactFields.VARARGS))
                || !(f.get(JavaArtifactFields.MODIFIERS) instanceof List<?> mods) || mods.contains("static")
                || !(f.get(JavaArtifactFields.CONTAINING_TYPE) instanceof String owner)) return false;
        var types = f.get(JavaArtifactFields.PARAMETER_TYPES);
        return List.of("Object").equals(types) || List.of(JavaCallProjectIndex.simpleName(owner)).equals(types);
    }

    // An inherited member type can win over the enclosing class name in a parameter.
    // Indexed nested types already compete in the simple-name probes for T and Object.
    private static boolean safeParents(Artifact owner, JavaCallProjectIndex index, Consumer<String> keys) {
        if (!"".equals(owner.fields().get(JavaArtifactFields.SUPERCLASS))) return false;
        var scope = JavaCallResolver.FileContext.ofDeclaringType(owner).orElseThrow();
        for (String raw : JavaCallProjectIndex.supertypeNames(owner)) {
            String name = JavaCallProjectIndex.eraseGenericArguments(raw);
            if (name.contains(".")) return false;
            keys.accept(JavaResolutionKeys.simpleName(name));
            String imported = scope.importsBySimpleName().get(name);
            var matches = index.typesBySimpleName(name).stream()
                    .filter(a -> (scope.packageName() + "." + name).equals(a.qualifiedName())).toList();
            if (imported == null && matches.size() == 1) {
                var parent = matches.getFirst();
                keys.accept(JavaResolutionKeys.kind(parent));
                keys.accept(JavaResolutionKeys.supertypes(parent));
                if (!parent.kind().equals("java.interface")
                        || !JavaCallProjectIndex.supertypeNames(parent).isEmpty()) return false;
            } else {
                // Closed list of JDK interfaces without member types. Never load project classes.
                if (!matches.isEmpty() || !List.of("java.io.Serializable", "java.lang.Appendable",
                        "java.lang.CharSequence", "java.lang.Cloneable", "java.lang.Comparable",
                        "java.lang.Runnable", "java.lang.Iterable", "java.lang.AutoCloseable")
                        .contains(imported == null ? "java.lang." + name : imported)) return false;
            }
        }
        return true;
    }

    private static boolean locals(MethodCallExpr call, String type) {
        var method = call.findAncestor(MethodDeclaration.class).orElse(null);
        if (method == null || method.getBody().isEmpty() || !method.getTypeParameters().isEmpty()
                || !(method.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration caller)
                || !(caller.getParentNode().orElse(null) instanceof CompilationUnit unit)
                || caller.isInterface() || !caller.getTypeParameters().isEmpty()
                || !caller.getExtendedTypes().isEmpty() || !caller.getImplementedTypes().isEmpty()
                || caller.getMembers().stream().anyMatch(m -> m.isTypeDeclaration()
                        && type.equals(m.asTypeDeclaration().getNameAsString()))
                || unit.getImports().stream().anyMatch(i -> i.isAsterisk()
                        || i.getName().getIdentifier().equals(type))) return false;
        var body = method.getBody().orElseThrow().getStatements();
        if (body.size() < 3 || !(body.get(2) instanceof ExpressionStmt statement)
                || !(statement.getExpression() instanceof MethodCallExpr outer)
                || outer != call && (outer.getScope().isPresent() || outer.getArguments().size() != 1
                        || outer.getArgument(0) != call)) return false;
        if (call.getRange().isEmpty() || body.get(1).getEnd().orElseThrow().line >= call.getBegin().orElseThrow().line
                || body.size() > 3 && body.get(3).getBegin().orElseThrow().line <= call.getEnd().orElseThrow().line) {
            return false;
        }
        String receiver = call.getScope().orElseThrow().asNameExpr().getNameAsString();
        String argument = call.getArgument(0).asNameExpr().getNameAsString();
        String first = local(body.get(0), type);
        String second = local(body.get(1), type);
        return !receiver.equals(argument) && (receiver.equals(first) && argument.equals(second)
                || receiver.equals(second) && argument.equals(first));
    }

    private static String local(Statement statement, String type) {
        if (!(statement instanceof ExpressionStmt s) || !s.getExpression().isVariableDeclarationExpr()) return "";
        var decl = s.getExpression().asVariableDeclarationExpr();
        if (!decl.isFinal() || decl.getVariables().size() != 1) return "";
        var variable = decl.getVariable(0);
        if (!variable.getType().asString().equals(type)
                || variable.getInitializer().filter(e -> e.isObjectCreationExpr()).isEmpty()) return "";
        var creation = variable.getInitializer().orElseThrow().asObjectCreationExpr();
        return creation.getType().asString().equals(type) && creation.getScope().isEmpty()
                && creation.getAnonymousClassBody().isEmpty() && creation.getArguments().isEmpty()
                ? variable.getNameAsString() : "";
    }
}
