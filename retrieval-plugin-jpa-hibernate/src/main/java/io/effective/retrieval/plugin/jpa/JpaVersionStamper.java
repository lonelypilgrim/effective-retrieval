package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import io.effective.retrieval.core.api.version.VersionEvidence;
import io.effective.retrieval.core.api.version.WriteOutcome;
import io.effective.retrieval.core.api.version.WriteResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 122 US1 (FR-009/010/011): stamps the three compact version fields onto each
 * {@code jpa.entity} artifact and records the file-scope decision in the injected store.
 *
 * <p>Band source per entity:
 * <ul>
 *   <li>a source-derived entity carries an {@code annotationType} field
 *       (e.g. {@code jakarta.persistence.Entity}) → {@link PersistenceApiAxisResolver#resolveFromAnnotation};</li>
 *   <li>an HBM-derived entity ({@code xmlSource=hibernate-hbm}, no persistence namespace) →
 *       {@link PersistenceApiAxisResolver#resolveUnknown} and one budgeted
 *       {@code framework_version_unknown} INFO per undecided entity (FR-010).</li>
 * </ul>
 *
 * <p>{@code db.table} and any non-entity artifact are passed through untouched (FR-009/D12). The
 * store write uses the conflict-aware {@code resolve(...)} so the US2 same-scope ambiguous path
 * (two extractors writing the same file-scope key with different bands) promotes the key; the
 * stamped projection reflects whatever the store currently holds for the key.
 */
final class JpaVersionStamper {

    private static final PersistenceApiAxisResolver RESOLVER = new PersistenceApiAxisResolver();

    private JpaVersionStamper() {
    }

    static List<Artifact> stamp(List<Artifact> artifacts, ExtractionContext context) {
        if (artifacts.isEmpty()) {
            return artifacts;
        }
        FrameworkSelectionStore store = context.frameworkSelectionStore();
        List<VersionEvidence> pomEvidence = context.pomVersionEvidence();
        context.budgetDiagnostics(JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_UNKNOWN,
                JpaVersionDiagnosticCodes.SAMPLE_LIMIT);
        context.budgetDiagnostics(JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_AMBIGUOUS,
                JpaVersionDiagnosticCodes.SAMPLE_LIMIT);

        // PASS ONE: resolve every entity's candidate and write it through the conflict-aware store. A
        // same-file-scope disagreement (two writes to the same :file:<relpath> key with differing bands —
        // e.g. a partially-migrated file with both a javax and a jakarta entity) promotes the key to the
        // jpa-conflict sentinel; the PROMOTING write emits exactly one budgeted ambiguous WARN (FR-003a).
        for (Artifact artifact : artifacts) {
            if (!"jpa.entity".equals(artifact.kind())) {
                continue;
            }
            String relpath = artifact.sourceLocation();
            FrameworkSelection candidate = resolve(artifact, relpath, pomEvidence);
            WriteResult write = store.resolve(candidate.frameworkDecisionId(), candidate,
                    PersistenceApiAxisResolver.BAND_CONFLICT, Confidence.HEURISTIC);
            if (PersistenceApiAxisResolver.BAND_UNKNOWN.equals(candidate.versionBand())) {
                context.emitBudgeted(unknownDiagnostic(artifact, relpath));
            }
            if (write.outcome() == WriteOutcome.AMBIGUOUS) {
                context.emitBudgeted(ambiguousDiagnostic(artifact, write.current()));
            }
        }
        // PASS TWO: stamp every entity from the FINAL store state for its file-scope key, so all artifacts
        // sharing a promoted key reflect jpa-conflict regardless of arrival order (FR-004 determinism).
        List<Artifact> stamped = new ArrayList<>(artifacts.size());
        for (Artifact artifact : artifacts) {
            if (!"jpa.entity".equals(artifact.kind())) {
                stamped.add(artifact);
                continue;
            }
            String decisionId = RESOLVER.fileDecisionId(artifact.sourceLocation());
            FrameworkSelection current = store.get(decisionId)
                    .orElseGet(() -> resolve(artifact, artifact.sourceLocation(), pomEvidence));
            stamped.add(withVersionFields(artifact, current.compactProjection()));
        }
        return stamped;
    }

    private static FrameworkSelection resolve(Artifact artifact, String relpath,
            List<VersionEvidence> pomEvidence) {
        Object annotationType = artifact.fields().get("annotationType");
        if (annotationType instanceof String type && !type.isBlank()) {
            return RESOLVER.resolveFromAnnotation(type, relpath, pomEvidence);
        }
        // HBM-derived entity: no persistence namespace is available in v1 → unknown (FR-010).
        return RESOLVER.resolveUnknown(relpath, pomEvidence);
    }

    private static Artifact withVersionFields(Artifact artifact, Map<String, Object> projection) {
        Map<String, Object> fields = new LinkedHashMap<>(artifact.fields());
        fields.putAll(projection);
        return new Artifact(artifact.id(), artifact.kind(), artifact.module(), artifact.name(),
                artifact.qualifiedName(), artifact.summary(), artifact.searchableText(),
                artifact.sourceLocation(), Map.copyOf(fields), artifact.producer(), artifact.generationId(),
                artifact.evidence());
    }

    private static Diagnostic unknownDiagnostic(Artifact artifact, String relpath) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", relpath);
        details.put("entityId", artifact.id());
        details.put("versionBand", PersistenceApiAxisResolver.BAND_UNKNOWN);
        return new Diagnostic(JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_UNKNOWN, DiagnosticSeverity.INFO,
                "No decisive persistence-API namespace evidence for " + artifact.id()
                        + "; recorded versionBand=jpa-unknown.",
                List.of(), relpath, List.of(),
                "Add a javax/jakarta persistence import or a persistence.xml namespace to decide the band.",
                artifact.generationId(), PersistenceApiAxisResolver.PLUGIN_ID, Map.copyOf(details));
    }

    /**
     * FR-003a: a same-file-scope evidence disagreement (two writes to the same {@code :file:<relpath>}
     * key with differing bands, e.g. a partially-migrated file with both a javax and a jakarta entity)
     * promoted the key to the {@code jpa-conflict} sentinel. The decision now lists both candidate bands
     * (sorted) — name them so the WARN is actionable.
     */
    private static Diagnostic ambiguousDiagnostic(Artifact artifact, FrameworkSelection promoted) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", artifact.sourceLocation());
        details.put("frameworkDecisionId", promoted.frameworkDecisionId());
        details.put("candidateBands", promoted.candidateBands());
        return new Diagnostic(JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_AMBIGUOUS, DiagnosticSeverity.WARN,
                "Conflicting persistence-API namespace evidence at " + artifact.sourceLocation()
                        + "; candidate bands " + promoted.candidateBands()
                        + " disagree at the same file scope; recorded versionBand=jpa-conflict.",
                List.of(), artifact.sourceLocation(), List.of(),
                "Migrate the file to a single javax/jakarta persistence namespace to resolve the band.",
                artifact.generationId(), PersistenceApiAxisResolver.PLUGIN_ID, Map.copyOf(details));
    }
}
