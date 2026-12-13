package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.AggregateEvidence;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Feature 348 (ROADMAP #185) — mints the {@code external.java.type} records for the external
 * fully-qualified names that in-tree code references; feature 499 makes each one a declared
 * cross-file aggregate.
 *
 * <h2>Everything except the evidence is a function of the FQN</h2>
 *
 * Name, module, summary and searchable text are derived from the qualified name alone, and the field
 * map is <b>empty</b>. That is not minimalism for its own sake — it is what makes every contribution
 * of the same record identical apart from its evidence, which is the contract the platform assembles
 * on. Every candidate field considered was either an order-dependent join across files (the external
 * type's own kind) or a project-wide aggregate (reference count, implementor count, posture), and
 * the producing extractor is per-file-safe: an incremental re-index recomputes over a subset, so a
 * stored aggregate would be quietly wrong while still reading as exact (spec FR-004a).
 *
 * <h2>One contribution per (FQN, referencing file)</h2>
 *
 * Feature 499: {@code external.java.type} is declared in
 * {@code JavaSourceRetrievalPlugin.crossFileAggregateKinds()}, so this factory emits one contribution
 * per (FQN, referencing file), carrying that file's sites only, and the platform assembles the
 * contributions of the run's raw union into one record — silently, with no duplicate-merge WARN and
 * no occurrence count. The fact cache keeps each file's own contribution, so an incremental run's union
 * holds exactly the contributions a full index produces, and every single-file edit gives the record a
 * forced rebuild gives (348's FR-015(a)/(c2) residuals are closed, not stated).
 *
 * <h2>The evidence says where it was REFERENCED</h2>
 *
 * A boundary record has no source location — the type is not declared in this repository — so its
 * evidence points at the in-tree sites that named it, and the reason text says exactly that. Each
 * contribution's evidence is {@link AggregateEvidence#assemble assembled} (collapsed, totally ordered,
 * capped), the same rule the platform applies to the union, so capping per file first loses nothing.
 */
final class ExternalBoundaryArtifactFactory {

    private static final String PRODUCER = "java-source";

    private ExternalBoundaryArtifactFactory() {
    }

    /**
     * The production entry point: append this run's boundary contributions to the artifacts it just
     * produced.
     *
     * <p>It asks nothing about what is in the project. A record that names something this repository
     * DOES declare is removed once, over the whole union, by the platform's placeholder-shadowing
     * rule — which is what keeps the incremental and full paths producing the same graph.
     */
    static List<Artifact> appendTo(List<Artifact> artifacts, String generationId) {
        if (artifacts == null || artifacts.isEmpty()) {
            return artifacts == null ? List.of() : artifacts;
        }
        List<Artifact> records = from(ExternalTypeReferences.from(artifacts), generationId);
        if (records.isEmpty()) {
            return artifacts;
        }
        List<Artifact> combined = new ArrayList<>(artifacts.size() + records.size());
        combined.addAll(artifacts);
        combined.addAll(records);
        return List.copyOf(combined);
    }

    /**
     * One contribution per (minting FQN, referencing file), in ascending (FQN, path) order. A site with
     * no source path — believed unreachable, since sites come from in-tree declaring types — groups
     * under the empty path as a contribution of its own. Such a contribution has no file to be cached
     * under, so a full run would keep it and an incremental run would not.
     */
    static List<Artifact> from(ExternalTypeReferences references, String generationId) {
        List<Artifact> records = new ArrayList<>();
        references.mintingByFqn().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    Map<String, List<ExternalTypeReferences.Reference>> byFile = new TreeMap<>();
                    for (ExternalTypeReferences.Reference site : entry.getValue()) {
                        byFile.computeIfAbsent(site.sourcePath() == null ? "" : site.sourcePath(),
                                ignored -> new ArrayList<>()).add(site);
                    }
                    byFile.values().forEach(sites -> records.add(record(entry.getKey(), sites, generationId)));
                });
        return List.copyOf(records);
    }

    private static Artifact record(String fqn, List<ExternalTypeReferences.Reference> sites,
            String generationId) {
        String simple = JavaCallProjectIndex.simpleName(fqn);
        return new Artifact(
                JavaExternalBoundaryFields.idOf(fqn),
                JavaExternalBoundaryFields.KIND,
                "root",
                simple,
                fqn,
                JavaExternalBoundaryFields.SUMMARY,
                fqn + " " + simple,
                // No source location: the type is not declared here, and a path borrowed from a
                // referencing file would read as one.
                null,
                Map.of(),
                PRODUCER,
                generationId,
                AggregateEvidence.assemble(sites.stream().map(site -> evidenceFor(fqn, site)).toList()));
    }

    private static Evidence evidenceFor(String fqn, ExternalTypeReferences.Reference site) {
        String reason = fqn + " referenced by " + site.declaringType().qualifiedName()
                + " at " + site.position() + " (declared outside this repository)";
        Integer line = site.line();
        // Feature 338's rule: a located line is the referencing declaration's starting line — real,
        // but not a bound on the reference itself — so PARTIAL_LINE; nothing located is FILE_LEVEL
        // rather than a fabricated line dressed as a partial one.
        return line != null
                ? new Evidence(PRODUCER, site.sourcePath(), line, line, "", reason,
                        Confidence.EXACT, EvidencePrecision.PARTIAL_LINE)
                : new Evidence(PRODUCER, site.sourcePath(), 1, 1, "", reason,
                        Confidence.EXACT, EvidencePrecision.FILE_LEVEL);
    }
}
