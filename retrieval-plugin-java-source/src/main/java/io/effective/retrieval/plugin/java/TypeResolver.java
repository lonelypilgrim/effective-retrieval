package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Feature 273 (CG1) — the SINGLE shared supertype/interface name resolver used by BOTH type-edge minting
 * (extends/implements) and the override ancestry walk, so the two paths cannot diverge (plan D2/D3/D4).
 *
 * <p>Resolution order for a source-written name, given the declaring (subtype) artifact:
 * <ol>
 *   <li><b>source branch</b> — erase generics, then exact-FQN match, then {@link JavaTypeScope}: simple
 *       -name lookup gated by enclosing scope / same-package / imports with nearest-scope selection,
 *       then a partially-qualified member reference. An ambiguous simple name (≥2 candidates reachable
 *       at the SAME scope depth) returns {@code null} (honesty path — never a guess).
 *       <p>Feature 346 moved this rule out of this class. Before it, a candidate's package came from
 *       splitting its qualified name at the last dot, so a nested type {@code pkg.Outer.Inner} reported
 *       {@code pkg.Outer} and could never be same-package reachable — a nested sibling either resolved
 *       to nothing or lost to a top-level homonym that merely looked like the only reachable candidate.
 *       The rule lives in {@link JavaTypeScope} so the census that sized the fix and the code that ships
 *       it are the same predicate rather than two that have to be reviewed for agreement.</li>
 *   <li><b>bytecode branch</b> — when the source branch fails, consult the declaring artifact's ASM-derived
 *       {@code enrichedSuperType}/{@code enrichedInterfaces} FQNs (populated by the artifact extractor when
 *       ASM is active). If one matches the written simple name AND a PROJECT artifact exists for that exact
 *       FQN, return it flagged {@code bytecodeConfirmed}. A genuinely-external enriched FQN (no project
 *       artifact) does NOT resolve — ASM is topology-invariant, so an edge to it would dangle.</li>
 * </ol>
 */
final class TypeResolver {

    /** A resolved supertype/interface: the target artifact + whether it was bytecode-FQN-disambiguated. */
    record Resolution(Artifact target, boolean bytecodeConfirmed) {
    }

    private final JavaCallProjectIndex index;
    private final JavaTypeScope scope;

    TypeResolver(JavaCallProjectIndex index) {
        this.index = index;
        this.scope = new JavaTypeScope(index);
    }

    Artifact type(String qualifiedName) {
        return index.type(qualifiedName).orElse(null);
    }

    /**
     * Feature 494: whether any project type (the five type kinds) has the simple name of {@code writtenName}
     * after normalising and erasing generics. Equal to a scan of every artifact, because the index keys
     * {@code typesBySimpleName} by the same function over the same artifacts and kinds.
     */
    boolean hasProjectTypeWithSimpleName(String writtenName) {
        String simple = JavaCallProjectIndex.simpleName(JavaCallProjectIndex.eraseGenericArguments(
                JavaCallProjectIndex.normalizeType(writtenName)));
        return !index.typesBySimpleName(simple).isEmpty();
    }

    /** Resolve {@code writtenName} relative to {@code declaring}; null when unresolvable (honesty path). */
    Resolution resolve(Artifact declaring, String writtenName) {
        String erased = JavaCallProjectIndex.eraseGenericArguments(
                JavaCallProjectIndex.normalizeType(writtenName));
        if (erased.isEmpty()) {
            return null;
        }
        // (1) source branch — exact FQN, then simple-name scope resolution, then a partially-qualified
        // member reference. Feature 346 moved the whole rule into JavaTypeScope so that the census
        // which sized it measures the same predicate this ships, rather than a second copy of it.
        Artifact viaSource = scope.resolveSourceBranch(declaring, erased, true);
        if (viaSource != null) {
            return new Resolution(viaSource, false);
        }
        // (2) bytecode branch — an ASM-enriched FQN that disambiguates THIS simple name to a project type.
        Artifact viaBytecode = resolveViaEnrichedFqn(declaring, JavaCallProjectIndex.simpleName(erased));
        if (viaBytecode != null) {
            return new Resolution(viaBytecode, true);
        }
        return null;
    }

    /**
     * Feature 346 (User Story 3): why {@code writtenName} produced no target, for the
     * unresolved-supertype diagnostic. {@code null} when no project type carries the simple name —
     * that third case is signalled by the reason's ABSENCE, so its payload is unchanged.
     */
    JavaTypeScope.Refusal explainRefusal(Artifact declaring, String writtenName) {
        String erased = JavaCallProjectIndex.eraseGenericArguments(
                JavaCallProjectIndex.normalizeType(writtenName));
        // The ERASED name, not its last segment: a qualified name never entered simple-name resolution,
        // so classifying it by whatever project type shares its last segment would state something false.
        return erased.isEmpty() ? null : scope.explainRefusal(declaring, erased);
    }

    /** Bytecode branch: an enriched (ASM-confirmed) FQN whose simple name matches AND has a project artifact. */
    private Artifact resolveViaEnrichedFqn(Artifact declaring, String simple) {
        for (String fqn : enrichedFqns(declaring)) {
            if (!simple.equals(JavaCallProjectIndex.simpleName(fqn))) {
                continue;
            }
            Optional<Artifact> target = index.type(fqn);
            if (target.isPresent()) {
                return target.get();
            }
        }
        return null;
    }

    private static List<String> enrichedFqns(Artifact declaring) {
        List<String> out = new ArrayList<>();
        Object superType = declaring.fields().get(JavaArtifactFields.ENRICHED_SUPER_TYPE);
        if (superType instanceof String s && !s.isBlank()) {
            out.add(s);
        }
        if (declaring.fields().get(JavaArtifactFields.ENRICHED_INTERFACES) instanceof List<?> ifaces) {
            ifaces.stream().map(String::valueOf).filter(n -> !n.isBlank()).forEach(out::add);
        }
        return out;
    }
}
