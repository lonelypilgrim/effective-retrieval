package io.effective.retrieval.core.runtime.fixcontext.risk;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 181 — the engine-internal fact authority. Computes the CLOSED {@link RiskFacts} bundle a rule may
 * reference: the four bounded graph reads ({@code inboundCallers}, {@code isPublicEntrypoint},
 * {@code isPersistedEntityMember}, {@code hasMigrationRisk}) MOVED VERBATIM from the pre-181
 * {@code FixContextReadModel.riskBlock}, AND the {@code u} set-union/dedup + {@code unresolvedDistinctPresent}
 * relational loop MOVED VERBATIM from the pre-181 {@code ChangeRiskScorer.uncertainty(...)}. The
 * dedup/set-union/relational derivation is engine-internal Java and is NOT — and must not be — rule-expressible
 * (FR-003). Bounded reads only ({@code artifact}/{@code linksFrom}/{@code linksTo}); never throws.
 */
public final class RiskFactProvider {

    // ===== honesty value sets (mirror the 153 scorer; namespaced strings only) =====
    static final String CONFIDENCE_HEURISTIC = "HEURISTIC";
    static final String STRATEGY_DECLARING_CLASS_FALLBACK = "declaring-class-fallback";

    // ===== feature 153 namespaced kind/link STRINGS (dataRisk + entrypoint reads; no plugin import) =====
    static final String KIND_JPA_ENTITY = "jpa.entity";
    static final String ID_PREFIX_JPA_ENTITY = "jpa.entity:";
    static final String LINK_MAPS_TO = "maps_to";
    static final String LINK_HAS_RISK = "has_risk";
    static final String KIND_MIGRATION_RISK = "migration.risk";
    static final String LINK_WEB_HANDLED_BY = "web.handled_by";
    static final String LINK_SPRING_ENDPOINT_HANDLED_BY = "spring.endpoint.handled_by";

    /**
     * Derive the CLOSED fact bundle for a subject. {@code edgeTypesNeeded} are the (already validated) edge
     * types any active {@code edgeCount("<type>")} rule references; each is pre-counted as the incident-edge
     * count over {@code linksFrom(subjectId) ∪ linksTo(subjectId)} (deterministic; bounded per-node reads).
     *
     * <p>{@code subjectArtifact} (feature 189) is the artifact ALREADY in scope at the
     * {@code FixContextReadModel.riskBlock} call site — the SAME object the 155 {@code crossModule}
     * projection reads — so the {@code crossed_boundary_count} fact cannot diverge from the projection
     * via a separate {@code snapshot.artifact(subjectId)} re-read.
     */
    public RiskFacts derive(GraphSnapshot snapshot, String subjectId, Artifact subjectArtifact,
                            String containingTypeId, List<Neighbor> callers, List<Neighbor> callees,
                            TestCoverageView coverage, Set<String> edgeTypesNeeded) {
        int inboundCallers = callers == null ? 0 : callers.size();
        boolean publicEntrypoint = isPublicEntrypoint(snapshot, subjectId, containingTypeId);
        boolean persistedEntityMember = isPersistedEntityMember(snapshot, containingTypeId);
        boolean deprecatedDeclaration = hasMigrationRisk(snapshot, subjectId);

        int interfaceAmbiguity = coverage == null ? 0 : coverage.notes().interfaceAmbiguityCount();
        UncertaintyDerivation uncertainty = uncertainty(callers, callees, interfaceAmbiguity);

        Map<String, Integer> edgeCounts = edgeCounts(snapshot, subjectId, edgeTypesNeeded);

        return new RiskFacts(
                coverage == null ? 0 : coverage.notes().callEvidenceCount(),
                coverage == null ? 0 : coverage.notes().namingOnlyCount(),
                inboundCallers,
                publicEntrypoint,
                persistedEntityMember,
                deprecatedDeclaration,
                uncertainty.unitCount(),
                uncertainty.unresolvedDistinctPresent(),
                interfaceAmbiguity,
                crossedBoundaryCount(snapshot, subjectArtifact, callers, callees),
                edgeCounts);
    }

    /** The {@code u} set-union + {@code unresolvedDistinctPresent} relational loop (verbatim from 153). */
    record UncertaintyDerivation(int unitCount, boolean unresolvedDistinctPresent) {
    }

    private static UncertaintyDerivation uncertainty(List<Neighbor> callers, List<Neighbor> callees,
                                                     int interfaceAmbiguity) {
        List<Neighbor> safeCallers = callers == null ? List.of() : callers;
        List<Neighbor> safeCallees = callees == null ? List.of() : callees;
        // Distinct uncertain-edge identities = {HEURISTIC edges} ∪ {declaring-class-fallback callee edges}.
        // Dedup by targetId so a HEURISTIC declaring-class-fallback callee counts ONCE.
        Set<String> uncertainEdges = new HashSet<>();
        for (Neighbor n : safeCallers) {
            if (CONFIDENCE_HEURISTIC.equals(n.confidence())) {
                uncertainEdges.add(n.targetId());
            }
        }
        for (Neighbor n : safeCallees) {
            if (CONFIDENCE_HEURISTIC.equals(n.confidence())
                    || STRATEGY_DECLARING_CLASS_FALLBACK.equals(n.resolutionStrategy())) {
                uncertainEdges.add(n.targetId());
            }
        }
        int u = uncertainEdges.size() + interfaceAmbiguity;

        boolean unresolvedDistinct = false;
        for (Neighbor n : concat(safeCallers, safeCallees)) {
            if (n.candidateCount() != null && n.candidateCount() > 1
                    && !uncertainEdges.contains(n.targetId())) {
                unresolvedDistinct = true;
                break;
            }
        }
        return new UncertaintyDerivation(u, unresolvedDistinct);
    }

    /**
     * Feature 189 (181-FU): the {@code crossed_boundary_count} fact — the number of DISTINCT modules, other
     * than the subject's own, reached by the bounded {@code calls} caller+callee neighbor lists. Replicates
     * the 155 {@code FixContextReadModel.crossModule} semantics exactly: subject module from the in-scope
     * {@code subjectArtifact} (root/blank → no fabricated boundary → 0); per-neighbor module re-read via a
     * bounded {@code snapshot.artifact(targetId)} with absent/blank → {@code "root"}; {@code targetId()} for
     * BOTH directions. Never throws (null snapshot/artifact/lists → 0) — the provider contract.
     */
    private static int crossedBoundaryCount(GraphSnapshot snapshot, Artifact subjectArtifact,
                                            List<Neighbor> callers, List<Neighbor> callees) {
        if (snapshot == null || subjectArtifact == null) {
            return 0;
        }
        String subjectModule = subjectArtifact.module();
        if (subjectModule == null || subjectModule.isBlank() || MODULE_ROOT.equals(subjectModule)) {
            return 0;
        }
        java.util.TreeSet<String> distinct = new java.util.TreeSet<>();
        for (Neighbor neighbor : concat(callers == null ? List.of() : callers,
                callees == null ? List.of() : callees)) {
            String module = snapshot.artifact(neighbor.targetId())
                    .map(Artifact::module)
                    .filter(m -> m != null && !m.isBlank())
                    .orElse(MODULE_ROOT);
            if (!subjectModule.equals(module)) {
                distinct.add(module);
            }
        }
        return distinct.size();
    }

    private static final String MODULE_ROOT = "root";

    private static Map<String, Integer> edgeCounts(GraphSnapshot snapshot, String subjectId,
                                                   Set<String> edgeTypesNeeded) {
        if (edgeTypesNeeded == null || edgeTypesNeeded.isEmpty() || snapshot == null || subjectId == null) {
            return Map.of();
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String type : edgeTypesNeeded) {
            counts.put(type, 0);
        }
        for (Link link : snapshot.linksFrom(subjectId)) {
            if (edgeTypesNeeded.contains(link.type())) {
                counts.merge(link.type(), 1, Integer::sum);
            }
        }
        for (Link link : snapshot.linksTo(subjectId)) {
            if (edgeTypesNeeded.contains(link.type())) {
                counts.merge(link.type(), 1, Integer::sum);
            }
        }
        return counts;
    }

    // ===== bounded graph reads (moved verbatim from FixContextReadModel.riskBlock) =====

    /** PUBLIC_ENTRYPOINT: subject is a spring.endpoint target OR its declaring class is a web.handled_by target. */
    private static boolean isPublicEntrypoint(GraphSnapshot snapshot, String subjectId, String containingTypeId) {
        if (snapshot == null || subjectId == null) {
            return false;
        }
        for (Link link : snapshot.linksTo(subjectId)) {
            if (LINK_SPRING_ENDPOINT_HANDLED_BY.equals(link.type())) {
                return true;
            }
        }
        if (containingTypeId != null) {
            for (Link link : snapshot.linksTo(containingTypeId)) {
                if (LINK_WEB_HANDLED_BY.equals(link.type())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** PERSISTED_ENTITY_MEMBER: the declaring-class FQN matches a jpa.entity with >=1 maps_to table. */
    private static boolean isPersistedEntityMember(GraphSnapshot snapshot, String containingTypeId) {
        if (snapshot == null || containingTypeId == null) {
            return false;
        }
        String fqn = declaringClassFqn(snapshot, containingTypeId);
        if (fqn == null || fqn.isBlank()) {
            return false;
        }
        String entityId = ID_PREFIX_JPA_ENTITY + fqn;
        Optional<Artifact> entity = snapshot.artifact(entityId);
        if (entity.isEmpty() || !KIND_JPA_ENTITY.equals(entity.get().kind())) {
            return false;
        }
        for (Link link : snapshot.linksFrom(entityId)) {
            if (LINK_MAPS_TO.equals(link.type())) {
                return true;
            }
        }
        return false;
    }

    /** DEPRECATED_DECLARATION: a 0-hop has_risk → migration.risk edge from the subject. */
    private static boolean hasMigrationRisk(GraphSnapshot snapshot, String subjectId) {
        if (snapshot == null || subjectId == null) {
            return false;
        }
        for (Link link : snapshot.linksFrom(subjectId)) {
            if (!LINK_HAS_RISK.equals(link.type())) {
                continue;
            }
            String targetKind = snapshot.artifact(link.targetId()).map(Artifact::kind).orElse("");
            if (KIND_MIGRATION_RISK.equals(targetKind)) {
                return true;
            }
        }
        return false;
    }

    private static String declaringClassFqn(GraphSnapshot snapshot, String containingTypeId) {
        return snapshot.artifact(containingTypeId)
                .map(a -> {
                    String qn = a.qualifiedName();
                    return qn == null || qn.isBlank() ? null : qn;
                })
                .orElse(null);
    }

    private static List<Neighbor> concat(List<Neighbor> a, List<Neighbor> b) {
        List<Neighbor> all = new ArrayList<>(a.size() + b.size());
        all.addAll(a);
        all.addAll(b);
        return all;
    }
}
