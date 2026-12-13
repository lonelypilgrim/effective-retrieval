package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 348 (ROADMAP #185) — the reference reader: every type name in a closed set of stored
 * artifact fields, classified by {@link ExternalTypeQualifier}.
 *
 * <h2>Why it reads stored fields and nothing else</h2>
 *
 * The Java extractor already stores every declared type name this feature needs — a type's
 * {@code superclass} and {@code interfaces}, and a member's {@code fieldType}, {@code returnType},
 * {@code parameterTypes}, {@code throwsTypes} and {@code componentType}. Reading them costs no
 * parsing and adds no AST walk, which is the difference between this feature and one that undoes the
 * index-time work of its immediate predecessor. It also makes the census's population and the
 * graph's population the same population by construction: both call this class.
 *
 * <p>The cost is stated rather than hidden — a local variable's declared type is on no artifact, so a
 * type whose only reference to an external name is a local declaration produces nothing here.
 *
 * <h2>Nothing here asks what is in the project (spec FR-012a)</h2>
 *
 * On an incremental re-index the Java extractor reads only the changed files, so {@code artifacts}
 * is a SUBSET. An earlier cut therefore asked a whole-project lookup whether each candidate was
 * in-tree — which made a record's existence depend on a global absence and broke the equivalence
 * between the incremental and full paths in BOTH directions: adding a type elsewhere left a stale
 * record, removing one failed to mint the record a full rebuild produces.
 *
 * <p>The global question is asked exactly once now, over the whole union, by the platform's
 * placeholder-shadowing rule. What this class produces is a pure function of one compilation unit's
 * imports and its own stored fields, so the two paths agree by construction.
 */
final class ExternalTypeReferences {

    // ---- the closed position set (spec FR-002a) ----------------------------------------------------

    static final String SUPERCLASS = JavaArtifactFields.SUPERCLASS;
    static final String INTERFACES = JavaArtifactFields.INTERFACES;
    static final String FIELD_TYPE = JavaArtifactFields.FIELD_TYPE;
    static final String RETURN_TYPE = JavaArtifactFields.RETURN_TYPE;
    static final String PARAMETER_TYPES = JavaArtifactFields.PARAMETER_TYPES;
    static final String THROWS_TYPES = JavaArtifactFields.THROWS_TYPES;
    static final String COMPONENT_TYPE = JavaArtifactFields.COMPONENT_TYPE;

    /** Every position this feature reads. Nothing outside it is a reference in v1. */
    static final List<String> POSITIONS =
            List.of(SUPERCLASS, INTERFACES, FIELD_TYPE, RETURN_TYPE, PARAMETER_TYPES,
                    THROWS_TYPES, COMPONENT_TYPE);

    /** The two positions whose edge type the clause fixes exactly. */
    static final Set<String> DECLARATION_POSITIONS = Set.of(SUPERCLASS, INTERFACES);

    static final String CHANNEL_DECLARATION = "declaration";
    static final String CHANNEL_USAGE = "usage";

    /**
     * One occurrence of a written type name in one closed position, with its single outcome.
     *
     * @param declaringType the in-tree type the position belongs to — the artifact itself for a
     *     supertype clause, the {@code containingType} for a member
     * @param outcome one token from the closed vocabulary. Never null: every reference is
     *     classified, and whether the name happens to be declared in this repository is a question
     *     the union rule answers later, not this one
     * @param upperCaseInitialRefusal whether arm (b), {@code canonical-name}, would have minted this name but for FR-002c's
     *     lower-case-initial condition. Carried on the record rather than recomputed, because these
     *     references land in two different refusal buckets and are invisible in either — and the
     *     census must report the price of that narrowing separately
     */
    record Reference(Artifact declaringType, String position, String channel, String written,
            String outcome, String fullyQualifiedName, String sourcePath, Integer line,
            boolean upperCaseInitialRefusal) {

        boolean mints() {
            return JavaExternalBoundaryFields.MINTING_OUTCOMES.contains(outcome);
        }
    }

    private static final Set<String> TYPE_KINDS = JavaExternalBoundaryFields.PROJECT_TYPE_KINDS;

    private final List<Reference> references;

    private ExternalTypeReferences(List<Reference> references) {
        this.references = List.copyOf(references);
    }

    List<Reference> references() {
        return references;
    }

    /** Only the references that produce a boundary record, keyed by FQN in first-seen order. */
    Map<String, List<Reference>> mintingByFqn() {
        Map<String, List<Reference>> byFqn = new LinkedHashMap<>();
        for (Reference reference : references) {
            if (reference.mints()) {
                byFqn.computeIfAbsent(reference.fullyQualifiedName(), key -> new ArrayList<>())
                        .add(reference);
            }
        }
        return byFqn;
    }

    static ExternalTypeReferences from(List<Artifact> artifacts) {
        List<Artifact> input = artifacts == null ? List.of() : artifacts;
        Map<String, Artifact> typesByFqn = new LinkedHashMap<>();
        for (Artifact artifact : input) {
            if (TYPE_KINDS.contains(artifact.kind()) && artifact.qualifiedName() != null) {
                typesByFqn.putIfAbsent(artifact.qualifiedName(), artifact);
            }
        }
        List<Reference> collected = new ArrayList<>();
        for (Artifact artifact : input) {
            Artifact declaringType = declaringTypeOf(artifact, typesByFqn);
            if (declaringType == null) {
                continue;
            }
            ExternalTypeQualifier.Scope scope = scopeFor(declaringType);
            for (String position : POSITIONS) {
                if (DECLARATION_POSITIONS.contains(position) && !TYPE_KINDS.contains(artifact.kind())) {
                    continue;
                }
                for (String written : namesAt(artifact, position)) {
                    collected.add(classify(artifact, declaringType, position, written,
                            withTypeVariables(scope, artifact, declaringType)));
                }
            }
        }
        return new ExternalTypeReferences(collected);
    }

    private static Reference classify(Artifact owner, Artifact declaringType, String position,
            String written, ExternalTypeQualifier.Scope scope) {
        String channel = DECLARATION_POSITIONS.contains(position) ? CHANNEL_DECLARATION : CHANNEL_USAGE;
        String path = evidencePath(owner);
        Integer line = evidenceLine(owner);
        ExternalTypeQualifier.Outcome outcome = ExternalTypeQualifier.qualify(written, scope);
        boolean upperCaseRefusal = !outcome.mints()
                && ExternalTypeQualifier.refusedOnlyByUpperCaseInitial(written, scope);
        return new Reference(declaringType, position, channel, written, outcome.token(),
                outcome.fullyQualifiedName(), path, line, upperCaseRefusal);
    }

    /**
     * The in-tree type a position belongs to. For a supertype clause that is the artifact itself; for
     * a member it is its {@code containingType}, which is where the compilation unit's imports and
     * package live. A member artifact carries neither, so without this step the single-type-import arm
     * could never fire and every usage reference would be undecidable.
     */
    private static Artifact declaringTypeOf(Artifact artifact, Map<String, Artifact> typesByFqn) {
        if (TYPE_KINDS.contains(artifact.kind())) {
            return artifact.qualifiedName() == null ? null : artifact;
        }
        Object containing = artifact.fields().get(JavaArtifactFields.CONTAINING_TYPE);
        return containing instanceof String fqn && !fqn.isBlank() ? typesByFqn.get(fqn) : null;
    }

    /**
     * The declaring type's scope plus the type variables in scope at THIS position — the member's own
     * type parameters and its declaring type's. Layered rather than folded into
     * {@link #scopeFor} because the type-variable set is per-member while the import scope is
     * per-compilation-unit, and conflating them would make a method's {@code <T>} visible to its
     * siblings.
     */
    private static ExternalTypeQualifier.Scope withTypeVariables(ExternalTypeQualifier.Scope base,
            Artifact owner, Artifact declaringType) {
        Set<String> variables = new java.util.LinkedHashSet<>(typeVariablesOf(owner));
        variables.addAll(typeVariablesOf(declaringType));
        if (variables.isEmpty()) {
            return base;
        }
        return new ExternalTypeQualifier.Scope() {
            @Override public List<String> normalImports() {
                return base.normalImports();
            }
            @Override public List<String> wildcardImports() {
                return base.wildcardImports();
            }
            @Override public boolean isTypeVariable(String simpleName) {
                return variables.contains(simpleName);
            }
        };
    }

    private static Set<String> typeVariablesOf(Artifact artifact) {
        Object value = artifact.fields().get(JavaArtifactFields.TYPE_PARAMETERS);
        if (!(value instanceof List<?> list)) {
            return Set.of();
        }
        Set<String> names = new java.util.LinkedHashSet<>();
        for (Object entry : list) {
            if (entry instanceof Map<?, ?> map && map.get("name") instanceof String name
                    && !name.isBlank()) {
                names.add(name);
            }
        }
        return names;
    }

    /**
     * The qualification scope of one in-tree type: its compilation unit's imports, and nothing else.
     *
     * <p>Package-private and shared, because {@link JavaInheritanceLinkExtractor} qualifies a name at
     * the exact point its resolver refused one — re-deriving the scope there would be a second
     * implementation of the same rule, and the two would only be kept in agreement by review.
     */
    static ExternalTypeQualifier.Scope scopeFor(Artifact declaringType) {
        Object importsObj = declaringType.fields().get(JavaArtifactFields.IMPORTS);
        Map<?, ?> imports = importsObj instanceof Map<?, ?> map ? map : Map.of();
        List<String> normal = asStringList(imports.get("normal"));
        List<String> wildcard = asStringList(imports.get("wildcard"));
        return new ExternalTypeQualifier.Scope() {
            @Override public List<String> normalImports() {
                return normal;
            }
            @Override public List<String> wildcardImports() {
                return wildcard;
            }
            @Override public boolean isTypeVariable(String simpleName) {
                return false;
            }
        };
    }

    private static List<String> namesAt(Artifact artifact, String position) {
        Object value = artifact.fields().get(position);
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).filter(name -> !name.isBlank()).toList();
        }
        if (value instanceof String single && !single.isBlank()) {
            return List.of(single);
        }
        return List.of();
    }

    private static String evidencePath(Artifact artifact) {
        for (Evidence evidence : artifact.evidence()) {
            if (evidence.sourcePath() != null && !evidence.sourcePath().isBlank()) {
                return evidence.sourcePath();
            }
        }
        return artifact.sourceLocation();
    }

    private static Integer evidenceLine(Artifact artifact) {
        return artifact.evidence().isEmpty() ? null : artifact.evidence().get(0).lineStart();
    }

    private static List<String> asStringList(Object value) {
        return value instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
    }
}
