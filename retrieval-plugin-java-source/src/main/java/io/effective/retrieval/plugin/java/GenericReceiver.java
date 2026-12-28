package io.effective.retrieval.plugin.java;

import static io.effective.retrieval.plugin.java.JavaArtifactFields.*;
import static io.effective.retrieval.plugin.java.JavaCallProjectIndex.*;
import static io.effective.retrieval.plugin.java.JavaResolutionKeys.*;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.CatchClause;
import io.effective.retrieval.core.api.model.Artifact;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Bind a field in this caller alone. An unproved formal must never enter ordinary name resolution. */
final class GenericReceiver {
    private final JavaCallResolver resolver;
    private final JavaCallProjectIndex index;
    private final Consumer<String> keys;
    private final String callerPackage;

    private GenericReceiver(JavaCallResolver resolver, Consumer<String> keys, String callerPackage) {
        this.resolver = resolver;
        this.index = resolver.index();
        this.keys = keys;
        this.callerPackage = callerPackage;
    }

    static boolean parameterizedParent(TypeDeclaration<?> type) {
        return type instanceof ClassOrInterfaceDeclaration c
                && c.getExtendedTypes().stream().anyMatch(t -> t.getTypeArguments().isPresent());
    }

    static boolean formal(JavaCallProjectIndex index, String owner, String spelling, Consumer<String> keys) {
        String name = eraseGenericArguments(spelling);
        if (name.isEmpty() || name.contains(".")) return false;
        keys.accept(fieldTypeShadow(owner, name));
        return index.type(owner).map(a -> parameters(a).stream().anyMatch(p -> name.equals(p.get("name"))))
                .orElse(false);
    }

    private static List<Map<?, ?>> parameters(Artifact type) {
        List<Map<?, ?>> result = new ArrayList<>();
        if (type.fields().get(TYPE_PARAMETERS) instanceof List<?> params) {
            for (Object item : params) if (item instanceof Map<?, ?> param) result.add(param);
        }
        return result;
    }

    static Optional<String> resolve(MethodCallExpr call, Expression scope, JavaVisibleVariables variables,
            JavaCallResolver resolver, JavaCallResolver.FileContext file, Consumer<String> keys,
            Supplier<Optional<String>> ordinary) {
        boolean bare = scope instanceof NameExpr;
        String name;
        if (scope instanceof NameExpr n) name = n.getNameAsString();
        else if (scope instanceof FieldAccessExpr f && f.getScope() instanceof ThisExpr self
                && self.getTypeName().isEmpty()) name = f.getNameAsString();
        else return ordinary.get();

        var index = resolver.index();
        String owner = file.enclosingType();
        if (bare && variables.declared(name)) {
            // A standalone local or parameter has no inherited field to disambiguate.
            // Preserve the ordinary overload and bytecode recovery paths for it.
            if (!variables.knownFormal(name) && !index.fieldsOf(owner).containsKey(name)) return ordinary.get();
            var spelling = variables.lookup(name, keys).orElse("");
            if (variables.knownFormal(name) && spelling.contains("[")) return Optional.empty();
            if (formal(index, owner, spelling, keys) || call.findAncestor(MethodDeclaration.class)
                    .stream().flatMap(m -> m.getTypeParameters().stream())
                    .anyMatch(p -> p.getNameAsString().equals(spelling))) return Optional.empty();
            return ordinary.get();
        }
        var caller = index.type(owner).orElse(null);
        var own = index.fieldsOf(owner).get(name);
        if (own != null && variables.knownFormal(name) && own.fieldType().contains("[")) return Optional.empty();
        if (caller == null || own != null
                || !variables.mayNeedBinding(name) || "".equals(caller.fields().get(SUPERCLASS))) return ordinary.get();
        var proof = new GenericReceiver(resolver, keys, file.packageName());
        return proof.lookup(caller, name, bare, call, variables.knownFormal(name), ordinary);
    }

    private Optional<String> lookup(Artifact child, String name, boolean bare, MethodCallExpr call, boolean known,
            Supplier<Optional<String>> ordinary) {
        var seen = new HashSet<String>();
        Map<String, Artifact> bindings = new HashMap<>();
        boolean samePackage = true;
        for (int depth = 0; depth < 2; depth++) {
            if (!seen.add(child.qualifiedName()) || !uniqueTopLevel(child) || !"java.class".equals(child.kind()))
                return Optional.empty();
            keys.accept(supertypes(child));
            if (!List.of().equals(child.fields().get(INTERFACES))) return known ? Optional.empty() : ordinary.get();
            String edge = String.valueOf(child.fields().get(SUPERCLASS));
            int open = edge.indexOf('<');
            if (edge.isEmpty() || open >= 0 && !edge.endsWith(">")) return ordinary.get();
            var scope = JavaCallResolver.FileContext.ofDeclaringType(child).orElse(null);
            if (scope == null) return Optional.empty();
            keys.accept(JavaResolutionKeys.scope(scope));
            var parent = named(open < 0 ? edge : edge.substring(0, open), child, scope);
            if (parent == null || !"java.class".equals(parent.kind()) || seen.contains(parent.qualifiedName()))
                return ordinary.get();
            String owner = parent.qualifiedName();
            JavaVisibleVariables.recordFieldProbe(index, owner, name, keys);
            var field = index.fieldsOf(owner).get(name);
            if (field != null && !formal(index, owner, field.fieldType(), keys)) {
                if ("private".equals(field.visibility()) || field.fieldType().contains("[")) return Optional.empty();
                if (known) {
                    var declaring = resolver.declaringScope(owner, scope, keys);
                    if (named(field.fieldType(), parent, declaring) == null) return Optional.empty();
                }
                return ordinary.get();
            }
            var args = open < 0 ? new String[0] : edge.substring(open + 1, edge.length() - 1).split(",", -1);
            var params = parameters(parent);
            if (args.length != params.size() || args.length > 8) return Optional.empty();
            Map<String, Artifact> next = new HashMap<>();
            for (int i = 0; i < args.length; i++) {
                String arg = args[i].trim();
                var param = params.get(i);
                if (!List.of().equals(param.get("bounds")) || !(param.get("name") instanceof String slot))
                    return Optional.empty();
                var actual = bindings.containsKey(arg) ? bindings.get(arg) : named(arg, child, scope);
                if (actual == null || !parameters(actual).isEmpty() || next.put(slot, actual) != null)
                    return Optional.empty();
            }
            samePackage &= callerPackage.equals(JavaTypeScope.packageField(parent));
            if (field != null) {
                keys.accept(genericField(owner, name, field.fieldType(), field.isStatic(), field.duplicate()));
                fieldType(owner, name, field.fieldType()).ifPresent(keys);
                keys.accept(supertypes(parent));
                var target = next.get(field.fieldType());
                if (target == null || field.isStatic() || field.duplicate() || "private".equals(field.visibility())
                        || !samePackage && "package-private".equals(field.visibility())
                        || !ordinaryMethod(call, bare, name) || !eligible(target, call)) return Optional.empty();
                if (!acyclicAbove(parent, seen)) return Optional.empty();
                if (!"public".equals(target.fields().get(VISIBILITY))
                        && !callerPackage.equals(JavaTypeScope.packageField(target))) return Optional.empty();
                return Optional.of(target.qualifiedName());
            }
            bindings = next;
            child = parent;
        }
        return ordinary.get();
    }

    // Validate up to eight additional headers, without searching them for a field.
    private boolean acyclicAbove(Artifact type, Set<String> seen) {
        for (int extra = 0; extra <= 8; extra++) {
            if (!seen.add(type.qualifiedName())) return false;
            keys.accept(supertypes(type));
            String parent = eraseGenericArguments(String.valueOf(type.fields().get(SUPERCLASS)));
            if (parent.isEmpty()) return true;
            if (extra == 8) return false;
            var scope = JavaCallResolver.FileContext.ofDeclaringType(type).orElse(null);
            if (scope == null) return false;
            keys.accept(JavaResolutionKeys.scope(scope));
            type = named(parent, type, scope);
            if (type == null || !"java.class".equals(type.kind())) return false;
        }
        return false;
    }

    private boolean uniqueTopLevel(Artifact type) {
        String fqn = type.qualifiedName();
        keys.accept(genericHeader(type));
        keys.accept(kind(type));
        keys.accept(visibility(type));
        keys.accept(JavaResolutionKeys.type(fqn));
        String pkg = JavaTypeScope.packageField(type);
        return fqn.equals(pkg.isEmpty() ? type.name() : pkg + "." + type.name())
                && !JavaTypeScope.isLocal(type) && !type.fields().containsKey("duplicateOccurrenceCount")
                && index.typesBySimpleName(JavaCallProjectIndex.simpleName(fqn)).stream().filter(a -> a.qualifiedName().equals(fqn)).count() == 1;
    }

    private Artifact named(String name, Artifact child, JavaCallResolver.FileContext scope) {
        if (name.isBlank() || name.matches(".*[<>?\\[\\]\\s].*")) return null;
        String leading = name.split("\\.", 2)[0];
        String shadow = fieldTypeShadow(child.qualifiedName(), leading);
        keys.accept(shadow);
        String imported = staticImport(child, leading);
        keys.accept(imported);
        keys.accept(staticImport(child, "*"));
        var statics = staticImports(child);
        if (fieldTypeShadows(child).contains(shadow) || statics.contains(imported)
                || statics.contains(staticImport(child, "*"))) return null;
        var match = resolver.resolveTypeTiered(name, scope, keys, true);
        if (match.candidates().size() != 1 || switch (match.tier()) {
            case SINGLE_IMPORT, PACKAGE, QUALIFIED -> false;
            default -> true;
        }) return null;
        var type = index.type(match.candidates().getFirst()).orElse(null);
        if (type == null || !uniqueTopLevel(type)
                || !("java.class".equals(type.kind()) || "java.interface".equals(type.kind()))) return null;
        return "public".equals(type.fields().get(VISIBILITY))
                || scope.packageName().equals(JavaTypeScope.packageField(type)) ? type : null;
    }

    private boolean eligible(Artifact target, MethodCallExpr call) {
        String owner = target.qualifiedName();
        String name = call.getNameAsString();
        keys.accept(methodAllArity(owner, name));
        var methods = index.methodCandidates(owner, name);
        for (var method : methods) keys.accept(genericMethod(method));
        if (methods.size() != 1) return false;
        var method = methods.getFirst();
        var fields = method.fields();
        if (!parameters(method).isEmpty() || parameterCount(method) != call.getArguments().size()
                || fields.containsKey("duplicateOccurrenceCount")
                || !(fields.get(MODIFIERS) instanceof List<?> mods) || mods.contains("static") || mods.contains("private"))
            return false;
        keys.accept(supertypes(target));
        return (call.getArguments().isEmpty() || supertypeNames(target).isEmpty())
                && (mods.contains("public") || "java.interface".equals(target.kind())
                    || callerPackage.equals(JavaTypeScope.packageField(target)));
    }

    private static boolean ordinaryMethod(MethodCallExpr call, boolean bare, String name) {
        for (Node node = call; node != null; node = node.getParentNode().orElse(null)) {
            if (node instanceof LambdaExpr || node instanceof ObjectCreationExpr obj && obj.getAnonymousClassBody().isPresent()
                    || bare && node instanceof CatchClause c && name.equals(c.getParameter().getNameAsString())) return false;
            if (node instanceof MethodDeclaration m) {
                return !m.isStatic() && m.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration type
                        && type.isTopLevelType() && !type.isInterface()
                        && (!bare || m.findAll(TypePatternExpr.class).stream().noneMatch(p -> name.equals(p.getNameAsString())));
            }
        }
        return false;
    }
}
