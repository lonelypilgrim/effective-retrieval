package io.effective.retrieval.plugin.springdata;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 154 (C-1, the correctness core) — a PURE function over an {@link InterfaceHeaderIndex} that
 * detects a Spring Data repository and resolves its entity by POSITIONAL type-variable substitution, with
 * the binding read from the {@code extends}-clause type STRINGS (NOT {@code typeParameters}).
 *
 * <p>Algorithm (normative FR-004): a bounded depth-5, cycle-guarded walk of the {@code extends} chain.
 * At each node an {@code extends} entry is a Spring marker iff its simple name ∈ {JpaRepository,
 * CrudRepository, PagingAndSortingRepository, Repository} AND the node's {@code imports} confirm the
 * {@code org.springframework.data.*} FQN; OR the node carries an import-confirmed {@code @RepositoryDefinition}
 * (O-1). {@code @NoRepositoryBean} nodes are valid BASES (added to {@code baseRepositories}) but are NOT
 * themselves detected. The marker's param-0 binding, substituted down the walk, is the entity simple name;
 * a still-unbound variable / wildcard / nested-generic non-simple-class → hierarchy-unresolved, NO link.
 */
final class RepositoryHierarchyResolver {

    static final String MARKER_JPA = "org.springframework.data.jpa.repository.JpaRepository";
    static final String MARKER_CRUD = "org.springframework.data.repository.CrudRepository";
    static final String MARKER_PAGING = "org.springframework.data.repository.PagingAndSortingRepository";
    static final String MARKER_REPOSITORY = "org.springframework.data.repository.Repository";
    static final String REPOSITORY_DEFINITION = "org.springframework.data.repository.RepositoryDefinition";
    static final String NO_REPOSITORY_BEAN = "org.springframework.data.repository.NoRepositoryBean";

    private static final Map<String, String> MARKER_FQN_BY_SIMPLE = Map.of(
            "JpaRepository", MARKER_JPA,
            "CrudRepository", MARKER_CRUD,
            "PagingAndSortingRepository", MARKER_PAGING,
            "Repository", MARKER_REPOSITORY);

    private static final int MAX_DEPTH = 5;

    private RepositoryHierarchyResolver() {
    }

    record Resolution(boolean detected, String markerType, String entityFqn, String diagnosticCode,
            List<String> baseRepositories) {
        Resolution {
            entityFqn = entityFqn == null ? "" : entityFqn;
            markerType = markerType == null ? "" : markerType;
            baseRepositories = List.copyOf(baseRepositories == null ? List.of() : baseRepositories);
        }

        static Resolution notDetected() {
            return new Resolution(false, "", "", null, List.of());
        }

        boolean unresolved() {
            return detected && entityFqn.isEmpty();
        }
    }

    static Resolution resolve(String interfaceFqn, InterfaceHeaderIndex index) {
        Optional<InterfaceHeader> start = index.byFqn(interfaceFqn);
        if (start.isEmpty()) {
            return Resolution.notDetected();
        }
        InterfaceHeader header = start.get();
        // A @NoRepositoryBean interface is a shared base, never minted as a repository itself.
        if (isNoRepositoryBean(header)) {
            return Resolution.notDetected();
        }

        // @RepositoryDefinition path: detection by import-confirmed annotation, entity from domainClass.
        if (hasRepositoryDefinition(header)) {
            String entityArg = repositoryDefinitionDomainClass(header);
            EntityFqnResolver.Resolution entity = entityArg == null ? null
                    : EntityFqnResolver.resolve(entityArg, header.imports(), header.declaringPackage());
            if (entity == null) {
                return new Resolution(true, REPOSITORY_DEFINITION, "",
                        SpringDataDiagnosticCodes.REPOSITORY_HIERARCHY_UNRESOLVED, List.of());
            }
            if (!entity.resolved()) {
                // The domainClass is a concrete simple name; only the FQN resolution failed → entity-unresolved.
                return new Resolution(true, REPOSITORY_DEFINITION, "",
                        SpringDataDiagnosticCodes.ENTITY_UNRESOLVED, List.of());
            }
            return new Resolution(true, REPOSITORY_DEFINITION, entity.fqn(), null, List.of());
        }

        return walk(header, index);
    }

    private static Resolution walk(InterfaceHeader start, InterfaceHeaderIndex index) {
        List<String> baseRepositories = new ArrayList<>();
        Set<String> visited = new LinkedHashSet<>();
        // The start node has no inbound binding.
        return walkFrom(start, Map.of(), 0, index, visited, baseRepositories);
    }

    private static Resolution walkFrom(InterfaceHeader node, Map<String, Bound> binding, int depth,
            InterfaceHeaderIndex index, Set<String> visited, List<String> baseRepositories) {
        if (depth > MAX_DEPTH || !visited.add(node.fqn())) {
            return Resolution.notDetected();
        }
        // 1) Detection: scan the extends clause IN SOURCE ORDER for an import-confirmed Spring marker. The
        // marker edge is one further hop, so it is in-bounds iff depth < MAX_DEPTH (the marker counts as
        // hop depth+1 ≤ 5).
        for (String extendsType : depth < MAX_DEPTH ? node.extendsTypes() : List.<String>of()) {
            String markerFqn = confirmedMarkerFqn(node, extendsType);
            if (markerFqn != null) {
                List<String> args = GenericTypeArgSplitter.typeArguments(extendsType);
                Bound entity = args.isEmpty() ? Bound.hierarchyUnresolved() : resolveArg(args.get(0), node, binding);
                if (!entity.resolved()) {
                    return new Resolution(true, markerFqn, "", entity.code(), List.copyOf(baseRepositories));
                }
                return new Resolution(true, markerFqn, entity.fqn(), null, List.copyOf(baseRepositories));
            }
        }
        // 2) No marker here: follow each custom-base extends entry (depth + 1), carrying the binding.
        for (String extendsType : node.extendsTypes()) {
            Optional<InterfaceHeader> base = index.resolveExtends(extendsType, node);
            if (base.isEmpty()) {
                continue; // an external/non-indexed base (or the framework marker, handled above)
            }
            InterfaceHeader baseHeader = base.get();
            baseRepositories.add(baseHeader.fqn());
            Map<String, Bound> childBinding = bindingFor(baseHeader, extendsType, node, binding);
            Resolution downstream = walkFrom(baseHeader, childBinding, depth + 1, index, visited, baseRepositories);
            if (downstream.detected()) {
                // Re-stamp baseRepositories with the full accumulated chain (deterministic walk order).
                return new Resolution(downstream.detected(), downstream.markerType(), downstream.entityFqn(),
                        downstream.diagnosticCode(), List.copyOf(baseRepositories));
            }
            // This base did not lead to a marker; remove it from the chain to keep bases marker-reachable.
            baseRepositories.remove(baseRepositories.size() - 1);
        }
        return Resolution.notDetected();
    }

    /**
     * Bind the base header's declared type-parameter NAMES positionally to the child's actual args, each
     * RESOLVED at introduction against the referencing node's context (so the resolved FQN is carried down
     * the walk regardless of where the marker is reached, L-3 / the cross-node import fix).
     */
    private static Map<String, Bound> bindingFor(InterfaceHeader base, String referenceTypeString,
            InterfaceHeader referencingNode, Map<String, Bound> parentBinding) {
        List<String> actualArgs = GenericTypeArgSplitter.typeArguments(referenceTypeString);
        List<String> paramNames = base.typeParameterNames();
        Map<String, Bound> binding = new LinkedHashMap<>();
        for (int i = 0; i < paramNames.size() && i < actualArgs.size(); i++) {
            binding.put(paramNames.get(i), resolveArg(actualArgs.get(i), referencingNode, parentBinding));
        }
        return binding;
    }

    /**
     * Resolve a single actual type argument to a {@link Bound}: a parent type-variable substitutes to its
     * already-resolved binding; a wildcard/array/nested-generic is unresolvable; a concrete simple name is
     * FQN-resolved against the referencing node's imports + package; a bare unbound single-variable token is
     * unresolvable.
     */
    private static Bound resolveArg(String arg, InterfaceHeader referencingNode, Map<String, Bound> binding) {
        if (arg == null || arg.isBlank()) {
            return Bound.hierarchyUnresolved();
        }
        String trimmed = arg.trim();
        // A reference to an already-bound parent type variable.
        if (binding.containsKey(trimmed)) {
            return binding.get(trimmed);
        }
        // The referencing node's OWN declared type variable that is not bound here → hierarchy-unresolved —
        // never resolve it as an entity FQN (e.g. OpenEndedRepository<T> extends JpaRepository<T,Long>).
        if (referencingNode.typeParameterNames().contains(trimmed)) {
            return Bound.hierarchyUnresolved();
        }
        // Wildcard / array / nested-generic non-simple-class → hierarchy-unresolved (not a simple entity class).
        if (trimmed.contains("?") || trimmed.contains("[") || trimmed.contains("<")) {
            return Bound.hierarchyUnresolved();
        }
        // A concrete simple class name at param 0: the HIERARCHY is fine; the entity-FQN resolution may fail
        // (wildcard-import / same-simple-name ambiguity) → entity-unresolved (NOT hierarchy-unresolved).
        EntityFqnResolver.Resolution resolution =
                EntityFqnResolver.resolve(trimmed, referencingNode.imports(), referencingNode.declaringPackage());
        return resolution.resolved() ? Bound.resolved(resolution.fqn()) : Bound.entityUnresolved();
    }

    private static String confirmedMarkerFqn(InterfaceHeader node, String extendsType) {
        String simpleName = GenericTypeArgSplitter.simpleName(extendsType);
        String markerFqn = MARKER_FQN_BY_SIMPLE.get(simpleName);
        if (markerFqn == null) {
            return null;
        }
        return importConfirms(node, markerFqn) ? markerFqn : null;
    }

    private static boolean importConfirms(InterfaceHeader node, String fqn) {
        return EntityImports.normal(node).contains(fqn);
    }

    private static boolean isNoRepositoryBean(InterfaceHeader header) {
        return header.annotations().contains("NoRepositoryBean") && importConfirms(header, NO_REPOSITORY_BEAN);
    }

    private static boolean hasRepositoryDefinition(InterfaceHeader header) {
        return header.annotations().contains("RepositoryDefinition") && importConfirms(header, REPOSITORY_DEFINITION);
    }

    private static String repositoryDefinitionDomainClass(InterfaceHeader header) {
        Map<String, String> values = header.annotationValues().get("RepositoryDefinition");
        if (values == null) {
            return null;
        }
        String domainClass = values.get("domainClass");
        if (domainClass == null || domainClass.isBlank()) {
            return null;
        }
        // annotationValues stores the literal ClassExpr.toString() — "Metric.class"; strip ".class" (L-2).
        String trimmed = domainClass.trim();
        return trimmed.endsWith(".class") ? trimmed.substring(0, trimmed.length() - ".class".length()) : trimmed;
    }

    /**
     * A resolved-at-introduction type binding: a concrete entity FQN, OR unresolved with the diagnostic code
     * distinguishing the cause — {@code entity_unresolved} (a concrete simple name whose FQN could not be
     * resolved: wildcard import / same-simple-name ambiguity) vs {@code repository_hierarchy_unresolved}
     * (a wildcard/array/nested-generic/type-variable type argument — not a simple entity class).
     */
    private record Bound(String fqn, String code) {
        static Bound resolved(String fqn) {
            return new Bound(fqn, null);
        }

        static Bound entityUnresolved() {
            return new Bound(null, SpringDataDiagnosticCodes.ENTITY_UNRESOLVED);
        }

        static Bound hierarchyUnresolved() {
            return new Bound(null, SpringDataDiagnosticCodes.REPOSITORY_HIERARCHY_UNRESOLVED);
        }

        boolean resolved() {
            return fqn != null;
        }
    }
}
