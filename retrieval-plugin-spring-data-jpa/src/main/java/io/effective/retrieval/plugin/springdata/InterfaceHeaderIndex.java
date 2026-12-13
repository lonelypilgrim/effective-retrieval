package io.effective.retrieval.plugin.springdata;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 154 (L-3) — an in-memory index of {@link InterfaceHeader}s keyed by fully-qualified name, built
 * once per extraction pass over ALL parsed interfaces from BOTH source roots so a cross-root {@code extends}
 * chain resolves. The {@link RepositoryHierarchyResolver} is a pure function over this index.
 *
 * <p>An ancestor named in an {@code extends} clause may be referenced by simple name; the index supports
 * resolving a simple name to a header via the referencing header's {@code imports} (or same-package), so the
 * walk can follow a custom-base chain.
 */
final class InterfaceHeaderIndex {

    private final Map<String, InterfaceHeader> byFqn = new LinkedHashMap<>();

    void add(InterfaceHeader header) {
        if (header != null && header.fqn() != null && !header.fqn().isBlank()) {
            // First declaration wins (deterministic); duplicate FQNs across roots are pathological.
            byFqn.putIfAbsent(header.fqn(), header);
        }
    }

    Optional<InterfaceHeader> byFqn(String fqn) {
        return Optional.ofNullable(byFqn.get(fqn));
    }

    List<InterfaceHeader> headers() {
        return List.copyOf(byFqn.values());
    }

    /**
     * Resolve an {@code extends}-clause reference (a possibly-simple type name) to an indexed header,
     * using the referencing header's imports + same-package, mirroring {@link EntityFqnResolver}. Returns
     * empty when the referenced base is not an indexed project interface (e.g. the framework marker).
     */
    Optional<InterfaceHeader> resolveExtends(String referenceTypeString, InterfaceHeader from) {
        String raw = GenericTypeArgSplitter.rawTypeName(referenceTypeString);
        if (raw.isBlank()) {
            return Optional.empty();
        }
        if (raw.contains(".") && byFqn.containsKey(raw)) {
            return Optional.of(byFqn.get(raw));
        }
        String simpleName = GenericTypeArgSplitter.simpleName(referenceTypeString);
        // An explicit normal import for the simple name pins the FQN.
        for (String normalImport : EntityImports.normal(from)) {
            if (normalImport.endsWith("." + simpleName) || normalImport.equals(simpleName)) {
                InterfaceHeader header = byFqn.get(normalImport);
                if (header != null) {
                    return Optional.of(header);
                }
            }
        }
        // Same-package fallback.
        String pkg = from.declaringPackage();
        if (!pkg.isBlank()) {
            InterfaceHeader header = byFqn.get(pkg + "." + simpleName);
            if (header != null) {
                return Optional.of(header);
            }
        }
        return Optional.empty();
    }
}
