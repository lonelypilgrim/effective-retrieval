package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class JpaEntityToTableLinkExtractor implements LinkExtractor {
    private static final String PRODUCER = JpaEvidenceFactory.PRODUCER;
    // Feature 102 (FR-013 / K2): bound the cross-qualifier divergence diagnostic.
    private static final int DIVERGENCE_SAMPLE_LIMIT = 20;

    private final JpaEntityExtractor delegate = new JpaEntityExtractor();

    @Override
    public List<Link> extract(LinkContext context) {
        detectQualifierDivergence(context);
        return delegate.links(context.artifacts());
    }

    /**
     * Feature 102 (FR-003/FR-014, K1/K2): the link phase sees the PRE-dedup artifact list, so the
     * detector first groups {@code db.table} artifacts by canonical id (collapsing same-identity
     * duplicates such as an unqualified SQL table and an unqualified JPA mapping). It then groups the
     * distinct ids by bare normalized table name and flags a divergence only when that bare name
     * exists at two qualification levels (at least one schema/catalog-qualified and at least one
     * unqualified). v1 keeps such artifacts distinct and emits one bounded WARN per bare name; the
     * code is preserved un-normalized in the indexing/manifest diagnostics.
     */
    private void detectQualifierDivergence(LinkContext context) {
        Map<String, Artifact> tablesById = new LinkedHashMap<>();
        for (Artifact artifact : context.artifacts()) {
            if ("db.table".equals(artifact.kind())) {
                tablesById.putIfAbsent(artifact.id(), artifact);
            }
        }
        if (tablesById.size() < 2) {
            return;
        }
        Map<String, List<Artifact>> byBareName = new LinkedHashMap<>();
        for (Artifact table : tablesById.values()) {
            Object bare = table.fields().get("tableNormalized");
            if (bare == null) {
                continue;
            }
            byBareName.computeIfAbsent(String.valueOf(bare), key -> new ArrayList<>()).add(table);
        }
        context.budgetDiagnostics(JpaExtractionDiagnosticCodes.TABLE_QUALIFIER_DIVERGENCE, DIVERGENCE_SAMPLE_LIMIT);
        boolean emitted = false;
        for (Map.Entry<String, List<Artifact>> entry : byBareName.entrySet()) {
            List<Artifact> group = entry.getValue();
            if (group.size() < 2) {
                continue;
            }
            boolean hasQualified = group.stream().anyMatch(this::isQualified);
            boolean hasUnqualified = group.stream().anyMatch(table -> !isQualified(table));
            if (!(hasQualified && hasUnqualified)) {
                continue;
            }
            context.emitBudgeted(divergenceDiagnostic(entry.getKey(), group));
            emitted = true;
        }
        if (emitted) {
            context.flushDiagnosticBudgets();
        }
    }

    private boolean isQualified(Artifact table) {
        return !isMissing(table, "schemaMissing") || !isMissing(table, "catalogMissing");
    }

    private boolean isMissing(Artifact table, String key) {
        Object value = table.fields().get(key);
        // Absent → treat as missing (unqualified). Boolean in-memory; String after a snapshot round-trip.
        return value == null || Boolean.parseBoolean(String.valueOf(value));
    }

    private Diagnostic divergenceDiagnostic(String bareName, List<Artifact> group) {
        List<String> ids = group.stream().map(Artifact::id).sorted().toList();
        Artifact first = group.get(0);
        Evidence evidence = first.evidence().isEmpty()
                ? new Evidence(PRODUCER, first.sourceLocation(), null, null, bareName,
                        "Table qualifier divergence", io.effective.retrieval.core.api.model.Confidence.HEURISTIC,
                        EvidencePrecision.FILE_LEVEL)
                : first.evidence().get(0);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("bareTable", bareName);
        details.put("divergingTableIds", ids);
        return new Diagnostic(JpaExtractionDiagnosticCodes.TABLE_QUALIFIER_DIVERGENCE, DiagnosticSeverity.WARN,
                "Table '" + bareName + "' is materialized at multiple qualification levels as distinct "
                        + "db.table artifacts " + ids + "; v1 keeps them distinct (cross-qualifier "
                        + "convergence deferred).",
                List.copyOf(ids), first.sourceLocation(), List.of(evidence),
                "Reconcile schema/catalog qualification of this table across SQL, JPA, and HBM sources.",
                first.generationId(), PRODUCER, Map.copyOf(details));
    }
}
