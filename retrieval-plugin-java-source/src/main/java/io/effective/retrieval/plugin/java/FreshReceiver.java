package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.plugin.java.JavaCallResolver.FileContext;
import io.effective.retrieval.plugin.java.JavaCallResolver.Tier;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/** Guards only the method immediately following a named creation. Never infer a chained return type here. */
final class FreshReceiver {
    private static final Set<Tier> SIMPLE = Set.of(Tier.PACKAGE, Tier.SINGLE_IMPORT);
    private static final Set<Tier> INTERFACE = Set.of(Tier.PACKAGE, Tier.SINGLE_IMPORT, Tier.QUALIFIED);

    private FreshReceiver() { }

    static Optional<String> owner(ObjectCreationExpr creation, MethodCallExpr call, JavaCallResolver resolver,
                                  FileContext context, Consumer<String> keys) {
        if (creation.getScope().isPresent() || creation.getAnonymousClassBody().isPresent()) {
            return Optional.empty();
        }
        // The caller identity uses the nearest named type. Anonymous bodies and enum constant
        // bodies can declare a same-named method that does not belong to that outer type.
        for (Node node = call; node != null; node = node.getParentNode().orElse(null)) {
            if (node instanceof EnumConstantDeclaration
                    || (node instanceof ObjectCreationExpr outer && outer.getAnonymousClassBody().isPresent())) {
                return Optional.empty();
            }
        }
        String spelling = creation.getType().getNameWithScope();
        int dot = spelling.indexOf('.');
        String leading = dot < 0 ? spelling : spelling.substring(0, dot);
        // FileContext ignores static imports. A statically imported nested class can shadow the package.
        if (creation.findCompilationUnit().orElseThrow().getImports().stream().anyMatch(i ->
                i.isStatic() && !i.isAsterisk() && i.getName().getIdentifier().equals(leading))) {
            return Optional.empty();
        }
        var type = resolver.resolveTypeTiered(spelling, context, keys, false);
        if (type.candidates().size() != 1 || !(SIMPLE.contains(type.tier()) || type.tier() == Tier.PARTIAL)) {
            return Optional.empty();
        }
        if (dot >= 0) {
            var holder = resolver.resolveTypeTiered(leading, context, keys, false);
            if (!SIMPLE.contains(holder.tier()) || holder.candidates().size() != 1
                    || !type.candidates().getFirst().equals(holder.candidates().getFirst() + spelling.substring(dot))) {
                return Optional.empty();
            }
        }
        String name = type.candidates().getFirst();
        Artifact owner = resolver.index().type(name).orElseThrow();
        keys.accept(JavaResolutionKeys.kind(owner));
        if (!owner.kind().equals("java.class") || JavaTypeScope.isLocal(owner)) {
            return Optional.empty();
        }
        // An added overload, even at another arity, must pull this caller into bounded relinking.
        String method = call.getNameAsString();
        keys.accept(JavaResolutionKeys.methodAllArity(name, method));
        var members = resolver.index().methodCandidates(name, method);
        int arity = call.getArguments().size();
        if (members.size() != 1 || JavaCallProjectIndex.parameterCount(members.getFirst()) != arity) {
            return Optional.empty();
        }
        if (arity > 0 && !uncontested(owner, method, resolver, keys)) {
            return Optional.empty();
        }
        return Optional.of(name);
    }

    // A declared zero-parameter method already wins over a varargs alternative. With arguments,
    // an inherited overload can win even when the owner declares only one method of this name.
    private static boolean uncontested(Artifact owner, String method, JavaCallResolver resolver, Consumer<String> keys) {
        if (method.equals("equals") || method.equals("wait")) {
            return false;
        }
        keys.accept(JavaResolutionKeys.supertypes(owner));
        var scope = FileContext.ofDeclaringType(owner);
        if (scope.isEmpty()) {
            return false;
        }
        keys.accept(JavaResolutionKeys.scope(scope.get()));
        for (String parent : JavaCallProjectIndex.supertypeNames(owner)) {
            String erased = JavaCallProjectIndex.eraseGenericArguments(parent);
            int dot = erased.indexOf('.');
            String leading = dot < 0 ? erased : erased.substring(0, dot);
            String staticKey = JavaResolutionKeys.staticImport(owner, leading);
            keys.accept(staticKey);
            var staticImports = JavaResolutionKeys.staticImports(owner);
            if (staticImports.contains(staticKey)) {
                return false;
            }
            // Exact qualified lookup alone would miss "pkg" shadowing the package in pkg.Mode.
            // Capture the prefix even on a miss so a later type addition invalidates the proof.
            if (dot >= 0) {
                String wildcard = JavaResolutionKeys.staticImport(owner, "*");
                keys.accept(wildcard);
                // Unindexed or inherited member types can also arrive via on-demand imports.
                if (staticImports.contains(wildcard) || !scope.get().wildcardImports().isEmpty()) {
                    return false;
                }
                Tier prefix = resolver.resolveTypeTiered(leading, scope.get(), keys, true).tier();
                if (prefix != Tier.NONE && prefix != Tier.FALLBACK) {
                    return false;
                }
            }
            var match = resolver.resolveTypeTiered(parent, scope.get(), keys, true);
            if (!INTERFACE.contains(match.tier()) || match.candidates().size() != 1) {
                return false;
            }
            String name = match.candidates().getFirst();
            Artifact api = resolver.index().type(name).orElseThrow();
            keys.accept(JavaResolutionKeys.kind(api));
            keys.accept(JavaResolutionKeys.supertypes(api));
            keys.accept(JavaResolutionKeys.methodAllArity(name, method));
            if (!api.kind().equals("java.interface") || !JavaCallProjectIndex.supertypeNames(api).isEmpty()
                    || !resolver.index().methodCandidates(name, method).isEmpty()) {
                return false;
            }
        }
        return true;
    }
}
