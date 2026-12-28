package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import io.effective.retrieval.core.api.model.Artifact;
import java.util.*;
import java.util.function.Consumer;

/** Resolve only a simple receiver left unbound by the caller's own lexical scope. */
final class EnclosingFields {
    private EnclosingFields() {}

    static boolean inScope(VariableDeclarator variable, MethodCallExpr call) {
        if (variable.getBegin().orElseThrow().isAfter(call.getBegin().orElseThrow())) return false;
        for (Node n = variable; n != null; n = n.getParentNode().orElse(null)) {
            if (n instanceof ForEachStmt loop) return loop.getBody().isAncestorOf(call);
            if (n instanceof TryStmt attempt) {
                // The declaration-order check above includes the resource's own initializer.
                return attempt.getTryBlock().isAncestorOf(call)
                        || attempt.getResources().stream().anyMatch(r -> r.isAncestorOf(call));
            }
            if (n instanceof BlockStmt || n instanceof ForStmt || n instanceof TypeDeclaration<?>)
                return n.isAncestorOf(call);
        }
        return false;
    }

    static void seed(MethodCallExpr call, TypeDeclaration<?> inner, JavaVisibleVariables variables,
            JavaCallResolver resolver, JavaCallResolver.FileContext file, Consumer<String> keys) {
        if (!inner.isNestedType() || !(call.getScope().orElse(null) instanceof NameExpr receiver)) return;
        String name = receiver.getNameAsString();
        if (variables.isVariable(name, keys)) return;
        var method = call.findAncestor(CallableDeclaration.class).orElse(null);
        if (method == null || method.getParentNode().orElse(null) != inner
                || method instanceof MethodDeclaration m && m.isStatic()
                || method.findAll(TypePatternExpr.class).stream().anyMatch(p -> p.getNameAsString().equals(name))) return;
        for (Node n = call; n != method; n = n.getParentNode().orElseThrow()) {
            if (n instanceof LambdaExpr lambda && lambda.getParameters().stream().anyMatch(p -> p.getNameAsString().equals(name))
                    || n instanceof CatchClause caught && caught.getParameter().getNameAsString().equals(name)
                    || n instanceof ObjectCreationExpr obj && obj.getAnonymousClassBody().isPresent()) return;
        }

        var chain = new ArrayList<ClassOrInterfaceDeclaration>();
        Node current = inner;
        while (current instanceof ClassOrInterfaceDeclaration type && !type.isInterface()) {
            if (chain.size() > 16) return;
            chain.add(type);
            current = type.getParentNode().orElse(null);
        }
        if (!(current instanceof CompilationUnit)) return;
        for (var type : chain) {
            String owner = JavaCallLinkExtractor.qualifiedTypeName(type, file.packageName());
            if (type.getFields().stream().flatMap(f -> f.getVariables().stream())
                    .filter(v -> v.getNameAsString().equals(name)).count() > 1) return;
            if (seedOrStop(owner, name, variables, resolver, file, keys) || type.isStatic()) return;
        }
    }

    /** Only proven absence permits a more distant lexical lookup. */
    private static boolean seedOrStop(String owner, String name, JavaVisibleVariables variables, JavaCallResolver resolver,
            JavaCallResolver.FileContext file, Consumer<String> keys) {
        var index = resolver.index();
        var queue = new ArrayDeque<String>();
        var seen = new HashSet<String>();
        queue.add(owner);
        String found = null;
        while (!queue.isEmpty()) {
            String fqn = queue.remove();
            if (!seen.add(fqn) || seen.size() > JavaCallLinkExtractor.MAX_SUPERTYPE_WALK) return true;
            Artifact type = index.type(fqn).orElse(null);
            if (type == null) return true;
            JavaVisibleVariables.recordFieldProbe(index, fqn, name, keys);
            var field = index.fieldsOf(fqn).get(name);
            var scope = resolver.declaringScope(fqn, file, keys);
            if (field != null && (owner.equals(fqn) || JavaCallLinkExtractor.fieldVisibleFrom(field,
                    file.packageName(), "java.interface".equals(type.kind())))) {
                JavaResolutionKeys.fieldType(fqn, name, field.fieldType()).ifPresent(keys);
                if (found != null || field.fieldType() == null || field.fieldType().contains("[")) return true;
                String shadow = JavaResolutionKeys.fieldTypeShadow(fqn, JavaCallProjectIndex.eraseGenericArguments(field.fieldType()));
                keys.accept(shadow);
                if (JavaResolutionKeys.fieldTypeShadows(type).contains(shadow)) return true;
                found = resolve(field.fieldType(), resolver, scope, keys, false);
                if (found == null) return true;
                continue;
            }
            keys.accept(JavaResolutionKeys.supertypes(type));
            JavaResolutionKeys.supertypeNameProbes(type).forEach(keys);
            for (var parent : JavaCallProjectIndex.supertypeNames(type)) {
                String resolved = resolve(parent, resolver, scope, keys, true);
                if (resolved == null) return true;
                queue.add(resolved);
            }
        }
        if (found == null) return false;
        variables.putDeclared(name, found);
        return true;
    }

    private static String resolve(String name, JavaCallResolver resolver, JavaCallResolver.FileContext scope,
            Consumer<String> keys, boolean header) {
        var resolution = resolver.resolveTypeTiered(name, scope, keys, header);
        return resolution.tier() != JavaCallResolver.Tier.FALLBACK && resolution.candidates().size() == 1
                && resolver.index().type(resolution.candidates().getFirst()).isPresent()
                ? resolution.candidates().getFirst() : null;
    }
}
