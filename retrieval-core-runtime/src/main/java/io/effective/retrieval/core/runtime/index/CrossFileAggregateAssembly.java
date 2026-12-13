package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.AggregateEvidence;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Feature 499 (D3, FR-003..FR-005): assembles the per-file contributions of a declared cross-file
 * aggregate kind (see {@link RetrievalPlugin#crossFileAggregateKinds()}) into one record, BEFORE the
 * coordinator's ordinary duplicate merge runs.
 *
 * <p>Each id group whose kind is declared and whose contributions agree on everything except evidence
 * and generation id is replaced, at the position of its first contribution, by ONE record: that shared
 * identity, the {@link AggregateEvidence#assemble assembled} evidence union, and the generation id of the
 * contribution holding the union's first {@link AggregateEvidence#CANONICAL_ORDER} entry (ties go to the
 * minimum generation id). The ordinary merge then sees a unique id, so it stamps no
 * {@code duplicate_artifact_merged} WARN and no occurrence count. A singleton group is normalised the
 * same way.
 *
 * <p>A group that violates the contract (any non-evidence difference, a different kind sharing the id)
 * is left untouched, so the ordinary merge handles it visibly, exactly as before this class existed.
 *
 * <p>Because the replacement is in place, the ordinary merge's ordering and its early return for a
 * collision-free list work on the assembled list unchanged.
 */
final class CrossFileAggregateAssembly {

    private static final Comparator<String> NULLS_FIRST = Comparator.nullsFirst(Comparator.naturalOrder());

    private CrossFileAggregateAssembly() {
    }

    /** The union of every active plugin's declared aggregate kinds; a null declaration counts as none. */
    static Set<String> aggregateKinds(Collection<? extends RetrievalPlugin> plugins) {
        if (plugins == null || plugins.isEmpty()) {
            return Set.of();
        }
        Set<String> kinds = new HashSet<>();
        for (RetrievalPlugin plugin : plugins) {
            Set<String> declared = plugin.crossFileAggregateKinds();
            if (declared != null) {
                for (String kind : declared) {
                    if (kind != null && !kind.isBlank()) {
                        kinds.add(kind);
                    }
                }
            }
        }
        return kinds.isEmpty() ? Set.of() : Collections.unmodifiableSet(kinds);
    }

    static boolean isAggregate(Set<String> aggregateKinds, Artifact artifact) {
        return !aggregateKinds.isEmpty() && artifact.kind() != null && aggregateKinds.contains(artifact.kind());
    }

    /**
     * FR-012: how many records {@code artifacts} adds to a count. A declared-aggregate id counts only the
     * first time {@code counted} sees it (one contribution per file, one record in the index); every other
     * artifact counts as today.
     */
    static int countRecords(List<Artifact> artifacts, Set<String> aggregateKinds, Set<String> counted) {
        if (artifacts == null) {
            return 0;
        }
        if (aggregateKinds.isEmpty()) {
            return artifacts.size();
        }
        int count = 0;
        for (Artifact artifact : artifacts) {
            if (!isAggregate(aggregateKinds, artifact) || counted.add(artifact.id())) {
                count++;
            }
        }
        return count;
    }

    /**
     * Returns {@code artifacts} itself when there is nothing to assemble (no declared kind, or no artifact
     * of one), else a new list with each conforming group replaced by its assembled record.
     */
    static List<Artifact> assemble(List<Artifact> artifacts, Set<String> aggregateKinds) {
        if (aggregateKinds == null || aggregateKinds.isEmpty() || artifacts == null || artifacts.isEmpty()) {
            return artifacts;
        }
        Set<String> aggregateIds = new HashSet<>();
        for (Artifact artifact : artifacts) {
            if (isAggregate(aggregateKinds, artifact)) {
                aggregateIds.add(artifact.id());
            }
        }
        if (aggregateIds.isEmpty()) {
            return artifacts;
        }
        // Every artifact sharing an aggregate id joins its group, whatever its kind, so a different kind
        // colliding on the id fails the identity check and falls back to the ordinary merge.
        Map<String, List<Artifact>> groups = new LinkedHashMap<>();
        for (Artifact artifact : artifacts) {
            if (aggregateIds.contains(artifact.id())) {
                groups.computeIfAbsent(artifact.id(), ignored -> new ArrayList<>()).add(artifact);
            }
        }
        Map<String, Artifact> assembled = new LinkedHashMap<>();
        for (Map.Entry<String, List<Artifact>> group : groups.entrySet()) {
            if (sameIdentity(group.getValue())) {
                assembled.put(group.getKey(), assembleGroup(group.getValue()));
            }
        }
        if (assembled.isEmpty()) {
            return artifacts;
        }
        List<Artifact> result = new ArrayList<>(artifacts.size());
        Set<String> emitted = new HashSet<>();
        for (Artifact artifact : artifacts) {
            Artifact record = assembled.get(artifact.id());
            if (record == null) {
                result.add(artifact);
            } else if (emitted.add(artifact.id())) {
                result.add(record);
            }
        }
        return result;
    }

    /** FR-003's identity: every component except {@code evidence} and {@code generationId}. */
    static boolean sameIdentity(List<Artifact> group) {
        Artifact first = group.get(0);
        for (int i = 1; i < group.size(); i++) {
            Artifact other = group.get(i);
            if (!Objects.equals(first.id(), other.id())
                    || !Objects.equals(first.kind(), other.kind())
                    || !Objects.equals(first.module(), other.module())
                    || !Objects.equals(first.name(), other.name())
                    || !Objects.equals(first.qualifiedName(), other.qualifiedName())
                    || !Objects.equals(first.summary(), other.summary())
                    || !Objects.equals(first.searchableText(), other.searchableText())
                    || !Objects.equals(first.sourceLocation(), other.sourceLocation())
                    || !Objects.equals(first.fields(), other.fields())
                    || !Objects.equals(first.producer(), other.producer())) {
                return false;
            }
        }
        return true;
    }

    private static Artifact assembleGroup(List<Artifact> group) {
        List<Evidence> union = new ArrayList<>();
        Artifact owner = null;
        Evidence ownerFirst = null;
        for (Artifact contribution : group) {
            union.addAll(contribution.evidence());
            // Evidence is never empty (the Artifact constructor requires it).
            Evidence first = Collections.min(contribution.evidence(), AggregateEvidence.CANONICAL_ORDER);
            if (owner == null) {
                owner = contribution;
                ownerFirst = first;
                continue;
            }
            int byEvidence = AggregateEvidence.CANONICAL_ORDER.compare(first, ownerFirst);
            if (byEvidence < 0 || (byEvidence == 0
                    && NULLS_FIRST.compare(contribution.generationId(), owner.generationId()) < 0)) {
                owner = contribution;
                ownerFirst = first;
            }
        }
        Artifact identity = group.get(0);
        return new Artifact(identity.id(), identity.kind(), identity.module(), identity.name(),
                identity.qualifiedName(), identity.summary(), identity.searchableText(),
                identity.sourceLocation(), identity.fields(), identity.producer(), owner.generationId(),
                AggregateEvidence.assemble(union));
    }
}
