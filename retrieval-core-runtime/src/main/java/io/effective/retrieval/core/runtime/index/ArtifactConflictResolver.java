package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.version.ConflictState;
import io.effective.retrieval.core.api.version.FrameworkDecisionId;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import io.effective.retrieval.core.api.version.SupportLevel;
import io.effective.retrieval.core.api.version.VersionConflictPlan;
import io.effective.retrieval.core.api.version.VersionScope;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 122 (FR-012, D7): the core-runtime seam invoked from dedup when two same-id artifacts both
 * carry a {@code versionBand} field. Core compares OPAQUE {@code versionBand} STRINGS only — it never
 * names {@code jpa-*}. Every framework-specific value (the conflict sentinel band, the conflict
 * confidence, the framework/axis/pluginId for the path-scope id, the namespaced diagnostic code) is
 * supplied as DATA via {@link VersionConflictPlan}.
 *
 * <p>On two DIFFERING non-sentinel bands the survivor is rewritten ({@code versionBand=<sentinel>},
 * {@code versionConfidence=<sentinel confidence>}, {@code frameworkDecisionId=<path-scope id>}) and a
 * path-scope CONFLICT {@link FrameworkSelection} is registered (sorted candidate bands, both source
 * paths). The path id is keyed at {@code min(relpath)} (D6) so it is arrival-order independent. Both
 * original file-scope decisions are LEFT INTACT in the store.
 */
public class ArtifactConflictResolver {

    /**
     * @return the rewritten survivor when a band conflict was resolved; empty when the two artifacts do
     *     not disagree on a non-sentinel band (no rewrite, no store mutation).
     */
    public Optional<Artifact> resolve(Artifact survivor, Artifact other, FrameworkSelectionStore store,
            VersionConflictPlan plan) {
        String survivorBand = bandOf(survivor);
        String otherBand = bandOf(other);
        if (survivorBand == null || otherBand == null) {
            return Optional.empty();
        }
        if (survivorBand.equals(otherBand)) {
            return Optional.empty();
        }
        String sentinel = plan.conflictSentinelBand();
        if (sentinel.equals(survivorBand) || sentinel.equals(otherBand)) {
            // One side is already the conflict survivor — nothing new to resolve.
            return Optional.empty();
        }
        String survivorRelpath = survivor.sourceLocation();
        String otherRelpath = other.sourceLocation();
        String minRelpath = survivorRelpath.compareTo(otherRelpath) <= 0 ? survivorRelpath : otherRelpath;
        String pathDecisionId = FrameworkDecisionId.of(plan.pluginId(), plan.frameworkId(), plan.axis(),
                VersionScope.ScopeType.PATH, minRelpath);

        // SORTED candidate bands (the FrameworkSelection constructor re-sorts as defense in depth).
        List<String> candidateBands = survivorBand.compareTo(otherBand) <= 0
                ? List.of(survivorBand, otherBand)
                : List.of(otherBand, survivorBand);
        VersionScope pathScope = new VersionScope(VersionScope.ScopeType.PATH, minRelpath);
        FrameworkSelection conflict = new FrameworkSelection(pathDecisionId, plan.pluginId(),
                plan.frameworkId(), plan.axis(), pathScope, sentinel, null, SupportLevel.UNKNOWN,
                plan.conflictConfidence(), ConflictState.CONFLICT, candidateBands, List.of());
        store.registerConflict(pathDecisionId, conflict);

        Map<String, Object> fields = new LinkedHashMap<>(survivor.fields());
        fields.put("versionBand", sentinel);
        fields.put("versionConfidence", plan.conflictConfidence().name());
        fields.put("frameworkDecisionId", pathDecisionId);
        Artifact rewritten = new Artifact(survivor.id(), survivor.kind(), survivor.module(), survivor.name(),
                survivor.qualifiedName(), survivor.summary(), survivor.searchableText(),
                survivor.sourceLocation(), fields, survivor.producer(), survivor.generationId(),
                survivor.evidence());
        return Optional.of(rewritten);
    }

    private static String bandOf(Artifact artifact) {
        Object band = artifact.fields().get("versionBand");
        return band instanceof String s && !s.isBlank() ? s : null;
    }
}
