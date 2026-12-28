package io.effective.retrieval.javaparse;

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import java.util.*;

/** Conservative source-local guard for a type hiding the package prefix of an annotation. */
public final class JavaAnnotationScope {
    private JavaAnnotationScope() {}

    public static boolean inheritedPrefix(ClassOrInterfaceDeclaration owner, String prefix) {
        if (owner.getExtendedTypes().isEmpty() && owner.getImplementedTypes().isEmpty()) return false;
        var unit = owner.findCompilationUnit().orElseThrow();
        var potentialAliases = new HashSet<String>();
        var types = new HashMap<String, List<ClassOrInterfaceDeclaration>>();
        for (var type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            if (!type.getExtendedTypes().isEmpty() || !type.getImplementedTypes().isEmpty())
                potentialAliases.add(type.getNameAsString());
            types.computeIfAbsent(type.getNameAsString(), k -> new ArrayList<>()).add(type);
        }
        // Keep ambiguous same-file matches unless the written qualifier excludes them. Ambiguity
        // may suppress a label but cannot choose a package over a shadowing type.
        var pending = new ArrayDeque<ClassOrInterfaceDeclaration>();
        Set<ClassOrInterfaceDeclaration> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        pending.add(owner);
        int budget = 256;
        while (!pending.isEmpty()) {
            var type = pending.remove();
            if (!seen.add(type)) continue;
            if (type.getMembers().stream().anyMatch(m -> m instanceof TypeDeclaration<?> t
                    && prefix.equals(t.getNameAsString()))) return true;
            for (var parents : List.of(type.getExtendedTypes(), type.getImplementedTypes())) {
                for (var parent : parents) {
                    var matching = types.getOrDefault(parent.getNameAsString(), List.of());
                    if ((budget -= 1 + matching.size()) < 0) return true;
                    for (var candidate : matching) {
                        if (parent.getScope().isEmpty() || compatible(candidate, parent.getNameWithScope(), potentialAliases))
                            pending.add(candidate);
                    }
                }
            }
        }
        return false;
    }

    private static boolean compatible(ClassOrInterfaceDeclaration candidate, String written,
                                      Set<String> potentialAliases) {
        var canonical = candidate.getFullyQualifiedName();
        if (canonical.isEmpty() || written.equals(canonical.get())) return true;
        String name = candidate.getNameAsString();
        var enclosing = candidate.getParentNode().orElse(null);
        // An inherited member may be qualified through a subclass anywhere in the path.
        // Keep such a candidate in the conservative guard, without asserting a binding.
        if (enclosing instanceof TypeDeclaration<?>) {
            for (String part : written.substring(0, written.lastIndexOf('.')).split("[.]")) {
                if (potentialAliases.contains(part)) return true;
            }
        }
        while (enclosing instanceof TypeDeclaration<?> outer) {
            name = outer.getNameAsString() + "." + name;
            if (written.equals(name)) return true;
            enclosing = outer.getParentNode().orElse(null);
        }
        return false;
    }
}
